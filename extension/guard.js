// FetchJet - runs before any script of the page. Ad scripts of some players listen on the window
// for every press and open their advert with it; listeners are called in the order they were
// added, so these come first and content.js keeps the presses on its button and menu to itself.
(function () {
  if (window.__fetchjetGuard) return;
  const guard = window.__fetchjetGuard = {
    types: ["pointerdown", "pointerup", "mousedown", "mouseup", "click", "auxclick", "dblclick", "touchstart", "touchend"],
    handler: null
  };
  for (const type of guard.types) {
    addEventListener(type, (e) => { if (guard.handler) guard.handler(e); }, true);
  }
})();
