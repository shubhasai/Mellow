// Keyboard diagnostics for phones, off unless the page address has ?debug=1.
//
// Shows, over the page, what happens when a text field is tapped: where the touch landed, when
// the app focused its typing field (and whether the browser still counted the tap as a user
// gesture), whether the on-screen keyboard came up, and a plain field to compare against.
// This is how the iOS 27 keyboard problem (see iosKeyboardFix.js) was found on a real iPhone.
(function () {
  if (!new URLSearchParams(location.search).has("debug")) return;

  var lines = [], box = null, cur = "-", t0 = Date.now();
  function log(m) {
    if (!box) {
      box = document.createElement("div");
      box.style.cssText = "position:fixed;left:0;right:0;top:0;z-index:2147483647;font:10px/1.3 ui-monospace,Menlo,monospace;" +
        "background:rgba(0,0,0,.8);color:#7CFC8A;padding:50px 6px 4px;pointer-events:none;white-space:pre-wrap;word-break:break-all";
      box.appendChild(document.createElement("div"));
      var plain = document.createElement("input");
      plain.placeholder = "plain test field: tap me";
      plain.addEventListener("focus", function () { log("PLAIN field focused"); });
      plain.style.cssText = "pointer-events:auto;font:16px system-ui;width:70%;margin-top:4px;padding:4px;border-radius:6px;" +
        "border:1px solid #7CFC8A;background:#fff;color:#000";
      box.appendChild(plain);
      document.documentElement.appendChild(box);
    }
    lines.push(((Date.now() - t0) / 1000).toFixed(1) + " " + m);
    if (lines.length > 14) lines.shift();
    box.firstChild.textContent = lines.join("\n");
  }

  var os = (navigator.userAgent.match(/OS (\d+_\d+(_\d+)?)/) || [])[1] || "?";
  log("iOS " + os + " " + (/CriOS/.test(navigator.userAgent) ? "Chrome" : "Safari") + " touch=" + navigator.maxTouchPoints);
  setTimeout(function () { log("keyboard fix active: " + !!window.mellowKeyboardFix); }, 3000);
  log("voice: SpeechRecognition=" + typeof window.SpeechRecognition + " webkit=" + typeof window.webkitSpeechRecognition +
    " secure=" + window.isSecureContext);

  // The shadow root Compose draws into.
  function root() {
    var all = document.querySelectorAll("*");
    for (var i = 0; i < all.length; i++) {
      if (all[i].shadowRoot && all[i].shadowRoot.querySelector("canvas")) return all[i].shadowRoot;
    }
    return null;
  }

  ["touchstart", "touchend", "pointerdown", "pointerup", "click"].forEach(function (type) {
    window.addEventListener(type, function (e) {
      cur = type;
      if (type === "pointerdown") log("TAP at " + Math.round(e.clientX) + "," + Math.round(e.clientY) + " type=" + e.pointerType);
      if (type === "pointerup") {
        setTimeout(function () {
          var r = root(), a = r && r.activeElement;
          log("  after tap: typing fields=" + (r ? r.querySelectorAll("input,textarea").length : -1) + ", focused=" + (a ? a.tagName : "none"));
        }, 700);
      }
    }, true);
    window.addEventListener(type, function () { setTimeout(function () { if (cur === type) cur = "-"; }, 0); }, false);
  });

  if (window.visualViewport) {
    var lastH = Math.round(visualViewport.height);
    visualViewport.addEventListener("resize", function () {
      var h = Math.round(visualViewport.height);
      if (Math.abs(h - lastH) > 80) log("VIEWPORT " + lastH + " -> " + h + (h < lastH ? "  (keyboard opened)" : "  (keyboard closed)"));
      lastH = h;
    });
  }

  var focus = HTMLElement.prototype.focus;
  HTMLElement.prototype.focus = function () {
    if ((this.tagName === "INPUT" || this.tagName === "TEXTAREA") && this.placeholder !== "plain test field: tap me") {
      var gesture = navigator.userActivation ? (navigator.userActivation.isActive ? "active" : "NOT active") : "n/a";
      var el = this;
      var size = function () {
        var b = el.getBoundingClientRect(), cs = getComputedStyle(el);
        return Math.round(b.width) + "x" + Math.round(b.height) + " z=" + cs.zIndex + " op=" + cs.opacity +
          " on page=" + el.isConnected + " active=" + (el.getRootNode().activeElement === el);
      };
      log("focus(" + this.tagName + ") during " + cur + ", gesture " + gesture + ", before " + size());
      var out = focus.apply(this, arguments);
      log("  right after: " + size());
      setTimeout(function () { log("  0.5s later: " + size()); }, 500);
      return out;
    }
    return focus.apply(this, arguments);
  };
})();
