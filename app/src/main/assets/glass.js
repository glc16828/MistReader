// Only the lens moves. Keep navigation buttons in place for keyboard and touch.
let previousTab = 0;
function mountLens(index) {
  const bar = document.querySelector("footer nav");
  if (!bar) return;
  const tabs = [...bar.querySelectorAll("button")];
  const lens = document.createElement("span");
  lens.className = "lens";
  lens.setAttribute("aria-hidden", "true");
  bar.prepend(lens);
  const selected = tabs[index] ? index : previousTab;
  const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;
  function move(x, scale = 1) {
    lens.style.transform =
      "translate3d(" + x + "%,0,0) scale(" + scale + "," + (2 - scale) + ")";
  }
  move(selected * 100);
  if (index >= tabs.length) lens.style.opacity = "0";
  else {
    tabs[index].setAttribute("aria-current", "page");
    if (!reduced && index !== previousTab && lens.animate) {
      const delta = index - previousTab;
      lens.animate(
        [
          previousTab,
          index - delta * 0.42,
          index + Math.sign(delta) * 0.06,
          index,
        ].map((x, i) => ({
          transform:
            "translate3d(" +
            100 * x +
            "%,0,0) scale(" +
            ["1", "1.23,.86", ".95,1.06", "1"][i] +
            ")",
          offset: [0, 0.31, 0.72, 1][i],
        })),
        { duration: 410, easing: "ease-out" },
      );
    }
    previousTab = index;
  }
  let drag = null;
  bar.addEventListener("pointerdown", (e) => {
    if (!e.isPrimary || e.button !== 0) return;
    const bounds = bar.getBoundingClientRect();
    drag = {
      id: e.pointerId,
      origin: e.clientX,
      left: bounds.left + 5,
      width: (bounds.width - 10) / tabs.length,
      active: false,
    };
  });
  bar.addEventListener("pointermove", (e) => {
    if (!drag || drag.id !== e.pointerId) return;
    if (!drag.active && Math.abs(e.clientX - drag.origin) < 7) return;
    drag.active = true;
    bar.setPointerCapture(e.pointerId);
    const slot = Math.max(
      0,
      Math.min(tabs.length - 1, (e.clientX - drag.left) / drag.width - 0.5),
    );
    drag.slot = slot;
    drag.target = Math.round(slot);
    lens.style.opacity = "1";
    lens.getAnimations?.().forEach((a) => a.cancel());
    move(100 * slot, reduced ? 1 : 1.14);
    lens.style.setProperty("--shine", 50 + (slot - drag.target) * 76 + "%");
  });
  bar.addEventListener("pointercancel", () => {
    drag = null;
    move(selected * 100);
    lens.style.opacity = index >= tabs.length ? "0" : "1";
  });
  bar.addEventListener("pointerup", (e) => {
    if (drag?.id !== e.pointerId) return;
    let d = drag;
    drag = null;
    if (d.active) {
      previousTab = d.slot;
      go(d.target);
    }
  });
}
