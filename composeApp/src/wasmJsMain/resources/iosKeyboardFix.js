// iOS 27 keyboard fix for the web app.
//
// Compose types into a hidden <input> inside its shadow root: 1px wide, transparent and stacked
// behind the canvas. Since iOS 27, Safari and Chrome on iPhone focus that input but no longer
// raise the keyboard for it. Making it a normal size and putting it above the canvas, while
// keeping it transparent and letting touches pass through, brings the keyboard back (checked on
// an iPhone 16 with iOS 27.0.1, Safari and Chrome). Only Apple touch devices are changed.
(function () {
  var ua = navigator.userAgent || "";
  var appleTouch = /iP(hone|ad|od)/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1);
  if (!appleTouch) return;
  window.mellowKeyboardFix = true;

  // Compose's typing field: one inside the app's shadow root, or one not yet attached to the page
  // (Compose can focus it before adding it). Ordinary inputs on the page are left alone.
  function isComposeField(el) {
    if (el.tagName !== "INPUT" && el.tagName !== "TEXTAREA") return false;
    if (!el.isConnected) return true;
    var root = el.getRootNode && el.getRootNode();
    return !!(root && root.host);
  }

  function prepare(el) {
    var s = el.style;
    s.setProperty("z-index", "10");
    s.setProperty("width", "200px");
    s.setProperty("height", "32px");
    s.setProperty("font-size", "16px"); // 16px or more, or iOS zooms the page in on focus
    s.setProperty("opacity", "1");
    s.setProperty("pointer-events", "none"); // touches still go to the app underneath
    s.setProperty("user-select", "text");
    s.setProperty("-webkit-user-select", "text");
    // Colour, caret and background stay transparent, as Compose set them.
    // Compose often creates this field during the tap and focuses it at once. Measuring it makes
    // the browser lay it out at the new size now, so iOS sees a real field when focus arrives.
    el.getBoundingClientRect();
    getComputedStyle(el).width;
  }

  var focus = HTMLElement.prototype.focus;
  HTMLElement.prototype.focus = function () {
    if (isComposeField(this)) prepare(this);
    return focus.apply(this, arguments);
  };
})();
