package com.ajmal.glassbudget;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Iterator;
import java.util.Locale;

/**
 * Notification automation for Fils.
 *
 * app.html posts its full state to the native shell on every save
 * (the ammSave / glassBudgetSave bridge). That state is stored here and
 * used to schedule, entirely on-device:
 *   - daily reminder      (settings.dailyReminder, settings.reminderTime)
 *   - daily summary       (settings.dailySummary,  settings.summaryTime)
 *   - weekly summary      (settings.weeklySummary, Sundays at summaryTime)
 *   - recurring due soon  (settings.recurAlerts,   09:00 the day before due)
 *   - budget alerts       (settings.budgetAlerts,  at settings.alertAt % and 100%)
 * Alarms are re-armed after each firing, after reboot, after an app
 * update and after time / time-zone changes. Summary text is computed
 * when the alarm fires, from the latest synced state.
 */
public final class Notifications {

    static final String PREFS = "fils_native";
    private static final String CHANNEL = "fils_reminders";
    private static final int ID_DAILY_REMINDER = 1001;
    private static final int ID_DAILY_SUMMARY = 1002;
    private static final int ID_WEEKLY_SUMMARY = 1003;
    private static final int ID_RECUR_BASE = 2000;
    private static final int MAX_RECUR = 50;

    private Notifications() {}

    public static class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            String kind = intent.getStringExtra("kind");
            String key = intent.getStringExtra("notifyKey");
            if (key != null) {
                prefs(context).edit().putBoolean(key, true).apply();
            }
            JSONObject root = loadState(context);
            String[] text = contentFor(kind, root, intent);
            int id = intent.getIntExtra("notifId", ID_DAILY_REMINDER);
            show(context, id, text[0], text[1]);
            // Arm the next occurrence (tomorrow / next week / next cycle).
            rescheduleAll(context);
        }
    }

    public static class BootReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            rescheduleAll(context);
        }
    }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Called on every app.html save. */
    public static void syncState(Context context, String payloadJson) {
        if (payloadJson == null || payloadJson.isEmpty()) return;
        prefs(context).edit().putString("state", payloadJson).apply();
        rescheduleAll(context);
        checkBudgetAlerts(context);
    }

    public static void ensureChannel(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Reminders & summaries", NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("Daily reminder, daily and weekly summaries, "
                + "recurring payments due soon, and budget alerts");
        nm.createNotificationChannel(channel);
    }

    public static void rescheduleAll(Context context) {
        ensureChannel(context);
        JSONObject root = loadState(context);
        JSONObject set = settings(root);

        if (bool(set, "dailyReminder", true)) {
            int[] t = time(set.optString("reminderTime", "20:00"), 20, 0);
            schedule(context, ID_DAILY_REMINDER, nextDaily(t[0], t[1]),
                    "dailyReminder", null, null, null);
        } else {
            cancel(context, ID_DAILY_REMINDER);
        }

        if (bool(set, "dailySummary", true)) {
            int[] t = time(set.optString("summaryTime", "21:00"), 21, 0);
            schedule(context, ID_DAILY_SUMMARY, nextDaily(t[0], t[1]),
                    "dailySummary", null, null, null);
        } else {
            cancel(context, ID_DAILY_SUMMARY);
        }

        if (bool(set, "weeklySummary", false)) {
            int[] t = time(set.optString("summaryTime", "21:00"), 21, 0);
            schedule(context, ID_WEEKLY_SUMMARY, nextWeekly(t[0], t[1]),
                    "weeklySummary", null, null, null);
        } else {
            cancel(context, ID_WEEKLY_SUMMARY);
        }

        for (int i = 0; i < MAX_RECUR; i++) cancel(context, ID_RECUR_BASE + i);
        if (bool(set, "recurAlerts", true)) scheduleRecurring(context, root);
    }

    /** Direct notify bridge (same shape the iOS shell accepts). */
    public static void scheduleCustomDaily(Context context, JSONObject msg) {
        ensureChannel(context);
        if (msg != null && msg.has("enabled") && !msg.optBoolean("enabled", true)) {
            cancel(context, ID_DAILY_REMINDER);
            return;
        }
        int hour = msg == null ? 21 : msg.optInt("hour", 21);
        int minute = msg == null ? 0 : msg.optInt("minute", 0);
        String title = msg == null ? "Fils" : msg.optString("title", "Fils");
        String body = msg == null ? "" : msg.optString("body", "");
        schedule(context, ID_DAILY_REMINDER, nextDaily(hour, minute),
                "custom", title, body, null);
    }

    // ---- recurring payments -------------------------------------------

    private static void scheduleRecurring(Context context, JSONObject root) {
        JSONArray items = root.optJSONArray("recurring");
        if (items == null) items = root.optJSONArray("recur");
        if (items == null) return;
        Calendar today = startOfToday();
        int slot = 0;
        for (int i = 0; i < items.length() && slot < MAX_RECUR; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            if (item.optBoolean("paused", false) || item.optBoolean("archived", false)) continue;
            if (item.has("active") && !item.optBoolean("active", true)) continue;
            String dueText = firstString(item, "nextDue", "dueDate", "nextDate", "date", "startDate");
            Calendar due = parseDay(dueText);
            if (due == null) continue;
            String freq = firstString(item, "freq", "frequency", "cycle", "period");
            while (due.before(today)) {
                if (!advance(due, freq)) break;
            }
            if (due.before(today)) continue;
            String name = firstString(item, "name", "title", "label");
            if (name.isEmpty()) name = "Recurring payment";
            double amount = Math.abs(item.optDouble("amount", item.optDouble("amt", 0)));
            String body = name + (amount > 0 ? " \u00b7 " + money(root, amount) : "")
                    + " is due " + dayLabel(due) + ".";
            String key = "recur_" + name + "_" + dayKey(due);
            Calendar alert = (Calendar) due.clone();
            alert.add(Calendar.DAY_OF_YEAR, -1);
            alert.set(Calendar.HOUR_OF_DAY, 9);
            alert.set(Calendar.MINUTE, 0);
            alert.set(Calendar.SECOND, 0);
            alert.set(Calendar.MILLISECOND, 0);
            if (alert.getTimeInMillis() <= System.currentTimeMillis()) {
                // Due today/tomorrow and the day-before moment has passed:
                // tell the user once now, then arm the next cycle.
                if (!prefs(context).getBoolean(key, false)) {
                    prefs(context).edit().putBoolean(key, true).apply();
                    show(context, ID_RECUR_BASE + slot, "Due soon", body);
                }
                Calendar next = (Calendar) due.clone();
                if (!advance(next, freq)) continue;
                Calendar nextAlert = (Calendar) next.clone();
                nextAlert.add(Calendar.DAY_OF_YEAR, -1);
                nextAlert.set(Calendar.HOUR_OF_DAY, 9);
                nextAlert.set(Calendar.MINUTE, 0);
                nextAlert.set(Calendar.SECOND, 0);
                nextAlert.set(Calendar.MILLISECOND, 0);
                if (nextAlert.getTimeInMillis() <= System.currentTimeMillis()) continue;
                String nextBody = name + (amount > 0 ? " \u00b7 " + money(root, amount) : "")
                        + " is due tomorrow.";
                schedule(context, ID_RECUR_BASE + slot, nextAlert.getTimeInMillis(),
                        "recurring", "Due soon", nextBody, "recur_" + name + "_" + dayKey(next));
            } else {
                schedule(context, ID_RECUR_BASE + slot, alert.getTimeInMillis(),
                        "recurring", "Due soon", body, key);
            }
            slot++;
        }
    }

    private static boolean advance(Calendar cal, String freq) {
        String f = freq == null ? "monthly" : freq.toLowerCase(Locale.US);
        if (f.contains("week")) cal.add(Calendar.DAY_OF_YEAR, 7);
        else if (f.contains("year") || f.contains("annual")) cal.add(Calendar.YEAR, 1);
        else if (f.contains("day") || f.contains("daily")) cal.add(Calendar.DAY_OF_YEAR, 1);
        else if (f.contains("quarter")) cal.add(Calendar.MONTH, 3);
        else cal.add(Calendar.MONTH, 1); // monthly is the app default
        return true;
    }

    // ---- budget alerts --------------------------------------------------

    public static void checkBudgetAlerts(Context context) {
        JSONObject root = loadState(context);
        JSONObject set = settings(root);
        if (!bool(set, "budgetAlerts", true)) return;
        JSONObject budgets = set.optJSONObject("budgets");
        if (budgets == null) budgets = set.optJSONObject("catBudgets");
        if (budgets == null) budgets = root.optJSONObject("budgets");
        if (budgets == null) return;
        double alertAt = set.optDouble("alertAt", 80);
        String month = new SimpleDateFormat("yyyy-MM", Locale.US)
                .format(Calendar.getInstance().getTime());
        Iterator<String> keys = budgets.keys();
        while (keys.hasNext()) {
            String category = keys.next();
            double budget = budgets.optDouble(category, 0);
            if (budget <= 0) continue;
            double spent = spentInMonth(root, month, category);
            double pct = spent / budget * 100.0;
            int threshold = pct >= 100 ? 100 : (pct >= alertAt ? (int) alertAt : 0);
            if (threshold == 0) continue;
            String key = "budget_" + month + "_" + category + "_" + threshold;
            if (prefs(context).getBoolean(key, false)) continue;
            prefs(context).edit().putBoolean(key, true).apply();
            String title = threshold >= 100 ? "Budget exceeded" : "Budget alert";
            String body = category + ": " + money(root, spent) + " of "
                    + money(root, budget) + " spent this month ("
                    + Math.round(pct) + "%).";
            show(context, 3000 + Math.abs(key.hashCode() % 500), title, body);
        }
    }

    // ---- notification text ----------------------------------------------

    private static String[] contentFor(String kind, JSONObject root, Intent intent) {
        if (kind == null) kind = "dailyReminder";
        switch (kind) {
            case "custom":
            case "recurring": {
                String title = intent.getStringExtra("title");
                String body = intent.getStringExtra("body");
                return new String[]{title == null ? "Fils" : title,
                        body == null ? "" : body};
            }
            case "dailySummary": {
                double[] totals = totalsForDays(root, 1);
                if (totals[2] == 0) {
                    return new String[]{"Daily summary",
                            "No transactions logged today. Tap to add one."};
                }
                return new String[]{"Daily summary",
                        "Today you spent " + money(root, totals[0])
                        + (totals[1] > 0 ? " and received " + money(root, totals[1]) : "")
                        + " across " + (int) totals[2]
                        + (totals[2] == 1 ? " transaction." : " transactions.")};
            }
            case "weeklySummary": {
                double[] totals = totalsForDays(root, 7);
                return new String[]{"Weekly summary",
                        "Last 7 days: spent " + money(root, totals[0])
                        + (totals[1] > 0 ? ", received " + money(root, totals[1]) : "")
                        + " across " + (int) totals[2] + " transactions."};
            }
            default: { // dailyReminder
                double[] totals = totalsForDays(root, 1);
                if (totals[2] == 0) {
                    return new String[]{"Fils",
                            "Nothing logged today yet. Tap to add a transaction \u2014 every fils counts."};
                }
                return new String[]{"Fils",
                        "You have logged " + (int) totals[2]
                        + (totals[2] == 1 ? " transaction" : " transactions")
                        + " today. Tap to review your day."};
            }
        }
    }

    /** Returns {spent, received, count} for the last N days including today. */
    private static double[] totalsForDays(JSONObject root, int days) {
        double spent = 0, received = 0, count = 0;
        JSONArray txs = root.optJSONArray("txs");
        if (txs == null) txs = root.optJSONArray("transactions");
        if (txs == null) return new double[]{0, 0, 0};
        Calendar from = startOfToday();
        from.add(Calendar.DAY_OF_YEAR, -(days - 1));
        String fromKey = dayKey(from);
        String todayKey = dayKey(startOfToday());
        for (int i = 0; i < txs.length(); i++) {
            JSONObject tx = txs.optJSONObject(i);
            if (tx == null) continue;
            String date = firstString(tx, "date", "day", "createdAt");
            if (date.length() < 10) continue;
            String day = date.substring(0, 10);
            if (day.compareTo(fromKey) < 0 || day.compareTo(todayKey) > 0) continue;
            double amount = tx.optDouble("amount", tx.optDouble("amt", 0));
            if (amount < 0) spent += -amount; else received += amount;
            count++;
        }
        return new double[]{spent, received, count};
    }

    private static double spentInMonth(JSONObject root, String month, String category) {
        double spent = 0;
        JSONArray txs = root.optJSONArray("txs");
        if (txs == null) txs = root.optJSONArray("transactions");
        if (txs == null) return 0;
        for (int i = 0; i < txs.length(); i++) {
            JSONObject tx = txs.optJSONObject(i);
            if (tx == null) continue;
            String date = firstString(tx, "date", "day", "createdAt");
            if (!date.startsWith(month)) continue;
            String cat = firstString(tx, "category", "cat");
            if (!cat.equalsIgnoreCase(category)) continue;
            double amount = tx.optDouble("amount", tx.optDouble("amt", 0));
            if (amount < 0) spent += -amount;
        }
        return spent;
    }

    // ---- plumbing ---------------------------------------------------------

    private static void show(Context context, int id, String title, String body) {
        ensureChannel(context);
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
                "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(context, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(id, notification);
    }

    private static PendingIntent pending(Context context, int id, String kind,
                                         String title, String body, String key) {
        Intent intent = new Intent(context, Receiver.class);
        intent.putExtra("kind", kind);
        intent.putExtra("notifId", id);
        if (title != null) intent.putExtra("title", title);
        if (body != null) intent.putExtra("body", body);
        if (key != null) intent.putExtra("notifyKey", key);
        return PendingIntent.getBroadcast(context, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void schedule(Context context, int id, long when, String kind,
                                 String title, String body, String key) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent pi = pending(context, id, kind, title, body, key);
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
            } else {
                // Still fires while idle; Android may batch it by a few
                // minutes until exact-alarm access is granted in Settings.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        }
    }

    private static void cancel(Context context, int id) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        Intent intent = new Intent(context, Receiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(context, id, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
    }

    private static JSONObject loadState(Context context) {
        String json = prefs(context).getString("state", null);
        if (json == null) return new JSONObject();
        try {
            return new JSONObject(json);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONObject settings(JSONObject root) {
        JSONObject set = root.optJSONObject("settings");
        if (set == null) set = root.optJSONObject("SET");
        if (set == null) set = root.optJSONObject("set");
        return set == null ? new JSONObject() : set;
    }

    private static boolean bool(JSONObject obj, String key, boolean fallback) {
        return obj.has(key) ? obj.optBoolean(key, fallback) : fallback;
    }

    private static int[] time(String text, int hour, int minute) {
        try {
            String[] parts = text.trim().split(":");
            int h = Integer.parseInt(parts[0]);
            int m = parts.length > 1 ? Integer.parseInt(parts[1].substring(0, 2)) : 0;
            if (h >= 0 && h <= 23 && m >= 0 && m <= 59) return new int[]{h, m};
        } catch (Exception ignored) {}
        return new int[]{hour, minute};
    }

    private static long nextDaily(int hour, int minute) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return cal.getTimeInMillis();
    }

    private static long nextWeekly(int hour, int minute) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        while (cal.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY
                || cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return cal.getTimeInMillis();
    }

    private static Calendar startOfToday() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal;
    }

    private static Calendar parseDay(String text) {
        if (text == null || text.length() < 10) return null;
        try {
            int year = Integer.parseInt(text.substring(0, 4));
            int month = Integer.parseInt(text.substring(5, 7)) - 1;
            int day = Integer.parseInt(text.substring(8, 10));
            Calendar cal = Calendar.getInstance();
            cal.set(year, month, day, 0, 0, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal;
        } catch (Exception e) {
            return null;
        }
    }

    private static String dayKey(Calendar cal) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.getTime());
    }

    private static String dayLabel(Calendar due) {
        Calendar today = startOfToday();
        long days = (due.getTimeInMillis() - today.getTimeInMillis()) / 86400000L;
        if (days <= 0) return "today";
        if (days == 1) return "tomorrow";
        return "on " + new SimpleDateFormat("EEE d MMM", Locale.US).format(due.getTime());
    }

    private static String firstString(JSONObject obj, String... keys) {
        for (String key : keys) {
            String value = obj.optString(key, "");
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String money(JSONObject root, double amount) {
        String currency = settings(root).optString("currency", "AED");
        if (currency.isEmpty()) currency = "AED";
        return currency + " " + String.format(Locale.US, "%,.2f", amount);
    }
}
