package com.ajmal.glassbudget;

import android.content.Intent;
import android.net.Uri;

/**
 * Android-only presentation layer for the shared app.html.
 * The iOS IPA and shared web app keep their Face ID / Shortcuts wording.
 * Inside the Android APK this replaces that guide with Android
 * biometrics, notifications and Tasker / MacroDroid automation, and
 * prefills the add form from fils://add deep links.
 */
final class AndroidGuide {
    private AndroidGuide() {}

    static String addCall(Intent intent) {
        String query = "";
        if (intent != null) {
            Uri data = intent.getData();
            if (data != null && data.getEncodedQuery() != null) {
                query = data.getEncodedQuery();
            }
        }
        String safe = query.replace("\\", "\\\\").replace("'", "\\'");
        return "window.__filsAndroidAdd&&window.__filsAndroidAdd('" + safe + "')";
    }

    static final String SCRIPT = "<script>" + String.join("\n",
        "(function(){",
        "'use strict';",
        "var GUIDE=[",
        "'<h2 style=\"margin:0 0 6px;font-size:22px\">Android guide</h2>',",
        "'<p style=\"margin:0 0 14px;opacity:.75\">Biometrics, notifications and automation for the Android APK.</p>',",
        "'<h3 style=\"margin:16px 0 6px\">Automation - Tasker / MacroDroid</h3>',",
        "'<p style=\"margin:0 0 8px;line-height:1.55\">Open a <code>fils://add</code> link and fils. opens the add form prefilled. Review the category and account, then tap <b>Add transaction</b> - nothing is saved until you confirm.</p>',",
        "'<p style=\"margin:0 0 8px\"><code style=\"word-break:break-all\">fils://add?amount=25&amp;merchant=Coffee</code></p>',",
        "'<ul style=\"margin:0 0 8px;padding-left:20px;line-height:1.55\">'+",
        "'<li><b>amount</b> - e.g. 25 or 25.50</li>'+",
        "'<li><b>merchant</b> or <b>note</b> - shown in the note field</li>'+",
        "'<li><b>type=income</b> - optional; expense is the default</li></ul>',",
        "'<p style=\"margin:0 0 8px;line-height:1.55\"><b>Tasker:</b> create a task, add <b>System &gt; Send Intent</b>, set Action to <code>android.intent.action.VIEW</code>, Data to your <code>fils://add?...</code> link and Target to Activity. Trigger it from an NFC tag, a wallet or bank notification, a time profile or a home-screen widget.</p>',",
        "'<p style=\"margin:0 0 8px;line-height:1.55\"><b>MacroDroid:</b> pick a trigger (NFC, notification, time or widget), then add the <b>Open Website</b> or <b>Send Intent</b> action with the same link.</p>',",
        "'<h3 style=\"margin:16px 0 6px\">Biometric lock</h3>',",
        "'<p style=\"margin:0 0 8px;line-height:1.55\">Go to <b>Settings &gt; Security</b> and turn on <b>Biometric lock</b>, then set a PIN fallback. fils. uses the fingerprint or face unlock already enrolled on this Android phone. If none is enrolled, add one in Android <b>Settings &gt; Security &amp; privacy &gt; Device unlock</b> first. Use <b>Lock now</b> to preview the lock screen.</p>',",
        "'<h3 style=\"margin:16px 0 6px\">Notifications</h3>',",
        "'<p style=\"margin:0 0 8px;line-height:1.55\">Go to <b>Settings &gt; Notifications</b> to turn on the daily reminder, weekly summary, subscription reminders and budget alerts, and set their times. Allow notifications when Android asks. If they are blocked, open Android <b>Settings &gt; Apps &gt; fils. &gt; Notifications</b> and allow them. If reminders arrive late, set battery use for fils. to <b>Unrestricted</b> in Android app settings.</p>'",
        "].join('');",
        "var REPLACEMENTS=[",
        "[/Face ID, PIN fallback/g,'Biometric lock, PIN fallback'],",
        "[/Face ID in the IPA or Safari/g,'Fingerprint or face unlock in the Android APK'],",
        "[/Face ID lock/g,'Biometric lock'],",
        "[/Face ID availability/g,'Biometric availability'],",
        "[/Unlock with Face ID/g,'Unlock with biometrics'],",
        "[/Face ID off/g,'Biometric lock off'],",
        "[/Face ID on/g,'Biometric lock on'],",
        "[/backup if Face ID fails/g,'backup if biometrics fail'],",
        "[/Face ID/g,'Biometrics'],",
        "[/Auto-log Apple Pay taps/g,'Auto-log with Android automation'],",
        "[/Apple Pay auto-log/g,'Android automation'],",
        "[/Apple Pay taps/g,'wallet taps'],",
        "[/Apple Pay/g,'Google Wallet'],",
        "[/Shortcuts automation/g,'Android automation'],",
        "[/Shortcuts/g,'Tasker / MacroDroid'],",
        "[/Shortcut/g,'automation'],",
        "[/amm:\\/\\/add/g,'fils://add'],",
        "[/as a push in the IPA/g,'as an Android notification in the APK'],",
        "[/in the IPA/g,'in the Android APK'],",
        "[/the IPA/g,'the Android APK'],",
        "[/\\bIPA\\b/g,'APK'],",
        "[/iPhone/g,'Android phone'],",
        "[/\\biOS\\b/g,'Android'],",
        "[/Safari/g,'your Android browser']",
        "];",
        "function fix(s){if(!s)return s;var out=s;for(var i=0;i<REPLACEMENTS.length;i++){out=out.replace(REPLACEMENTS[i][0],REPLACEMENTS[i][1]);}return out;}",
        "function walk(){",
        " if(!document.body)return;",
        " var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);",
        " var nodes=[];var n;while((n=walker.nextNode())){nodes.push(n);}",
        " nodes.forEach(function(node){",
        "  var p=node.parentElement;if(!p||/^(SCRIPT|STYLE)$/.test(p.tagName))return;",
        "  var fixed=fix(node.nodeValue);if(fixed!==node.nodeValue)node.nodeValue=fixed;",
        " });",
        " document.querySelectorAll('[aria-label],[placeholder],[title]').forEach(function(el){",
        "  ['aria-label','placeholder','title'].forEach(function(attr){",
        "   var v=el.getAttribute(attr);if(!v)return;var f=fix(v);if(f!==v)el.setAttribute(attr,f);",
        "  });",
        " });",
        "}",
        "function removeIosOnly(){",
        " document.querySelectorAll('button').forEach(function(b){",
        "  if(/IPA Face ID code/.test(b.textContent||''))b.remove();",
        " });",
        "}",
        "function replaceGuide(){",
        " var heads=document.querySelectorAll('h1,h2,h3,h4');",
        " for(var i=0;i<heads.length;i++){",
        "  if((heads[i].textContent||'').trim()!=='Automation guide')continue;",
        "  var card=heads[i];",
        "  while(card.parentElement&&card.parentElement!==document.body){",
        "   var parent=card.parentElement;var text=parent.textContent||'';",
        "   if(text.length>2200)break;",
        "   if(parent.querySelector('input,select,textarea'))break;",
        "   if(/Merchant rules|Add rule/.test(text))break;",
        "   var hasBack=false;",
        "   parent.querySelectorAll('button,a').forEach(function(el){",
        "    if(/^(Back|\\u2190)$/.test((el.textContent||'').trim()))hasBack=true;",
        "   });",
        "   if(hasBack)break;",
        "   card=parent;",
        "  }",
        "  if(card!==heads[i]&&!card.dataset.androidGuide){",
        "   card.innerHTML=GUIDE;card.dataset.androidGuide='1';",
        "  }",
        "  return;",
        " }",
        "}",
        "function apply(){replaceGuide();removeIosOnly();walk();}",
        "window.__filsAndroidAdd=function(query){",
        " var params=new URLSearchParams(query||'');",
        " var add=document.querySelector('[aria-label=\"Add transaction\"]');",
        " if(add)add.click();",
        " setTimeout(function(){",
        "  var dlg=document.querySelector('[role=\"dialog\"][aria-label=\"Add transaction\"]')||document;",
        "  var buttons=Array.prototype.slice.call(dlg.querySelectorAll('button'));",
        "  function tap(label){var b=buttons.filter(function(x){return (x.textContent||'').trim()===label;})[0];if(b)b.click();}",
        "  if(params.get('type')==='income')tap('Income');",
        "  var amount=(params.get('amount')||'').replace(/[^0-9.]/g,'');",
        "  amount.split('').forEach(function(ch){",
        "   if(ch==='.'){",
        "    var dot=buttons.filter(function(x){return x.getAttribute('aria-label')==='Decimal point'||(x.textContent||'').trim()==='.';})[0];",
        "    if(dot)dot.click();",
        "   }else{tap(ch);}",
        "  });",
        "  var note=params.get('note')||params.get('merchant')||'';",
        "  var input=dlg.querySelector('input[aria-label^=\"Note\"],textarea[aria-label^=\"Note\"]');",
        "  if(input&&note){input.focus();input.value=note;input.dispatchEvent(new Event('input',{bubbles:true}));input.dispatchEvent(new Event('change',{bubbles:true}));}",
        "  apply();",
        " },450);",
        "};",
        "document.addEventListener('DOMContentLoaded',function(){",
        " apply();",
        " var pending=false;",
        " new MutationObserver(function(){",
        "  if(pending)return;pending=true;",
        "  setTimeout(function(){pending=false;apply();},60);",
        " }).observe(document.documentElement,{childList:true,subtree:true,characterData:true});",
        "});",
        "})();"
    ) + "</script>";
}
