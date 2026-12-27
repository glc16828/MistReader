// Buttons keep their real hit areas while the highlight stretches between them.
const mountLens = (() => {
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  let previous = 0;
  let release = null;
  let sync = null;
  window.addEventListener("resize", () => sync?.());
  window.addEventListener("pageshow", () => sync?.());
  function pose(slot, width = 1, height = 1, y = 0) {
    return `translate3d(${slot * 100}%,${y}px,0) scale(${width},${height})`;
  }
  return function mountLens(index) {
    const bar = document.querySelector("footer nav");
    if (!bar) return;
    const tabs = [...bar.querySelectorAll("button")];
    const search = bar.parentElement.querySelector(".circle");
    const selected = tabs[index] ? index : previous;
    const searching = !tabs[index];
    const lens = document.createElement("span");
    lens.className = "lens";
    lens.setAttribute("aria-hidden", "true");
    bar.setAttribute("aria-label", "主导航");
    bar.prepend(lens);
    search?.setAttribute("aria-label", "搜索");
    (tabs[index] || search)?.setAttribute("aria-current", "page");
    lens.style.opacity = searching ? "0" : "1";
    lens.style.setProperty("--slots", tabs.length);
    let drag, spring, frame;

    // Android accepts viewport fractions. Sample the actual animated bounds,
    // not an estimated slot. Avoid bridge traffic when the glass is at rest.
    const report = () => {
      frame = 0;
      if (!bar.isConnected) {
        if (sync === schedule) sync = null;
        return;
      }
      const target = searching && !drag?.active ? search : lens;
      if (!target || !innerWidth || !innerHeight) return;
      const rect = target.getBoundingClientRect();
      window.Mist?.lens?.(
        rect.x / innerWidth,
        rect.y / innerHeight,
        rect.width / innerWidth,
        rect.height / innerHeight,
      );
      if (spring?.playState === "running") schedule();
    };
    function schedule() {
      if (!frame && window.Mist?.lens) frame = requestAnimationFrame(report);
    }
    sync = schedule;
    function settle(start, end) {
      spring?.cancel();
      lens.style.transform = pose(end);
      if (
        start &&
        !searching &&
        !(reduced.matches || document.body.classList.contains("reduced")) &&
        lens.animate
      ) {
        const delta = end - start.slot;
        const mid = start.slot + delta * 0.57;
        const bounce =
          Math.sign(delta) * Math.min(0.065, Math.abs(delta) * 0.22);
        spring = lens.animate(
          [
            { transform: start.pose, offset: 0 },
            {
              transform: pose(mid, start.drag ? 1.04 : 1.21, 0.91),
              offset: 0.3,
            },
            { transform: pose(end + bounce, 0.95, 1.065), offset: 0.65 },
            { transform: pose(end - bounce * 0.12, 1.02, 0.99), offset: 0.86 },
            { transform: pose(end) },
          ],
          {
            duration: start.drag ? 305 : 410,
            easing: "cubic-bezier(.21,.54,.35,1)",
          },
        );
        spring.onfinish = schedule;
      }
      schedule();
    }
    settle(
      release ||
        (selected === previous
          ? null
          : { slot: previous, pose: pose(previous) }),
      selected,
    );
    previous = selected;
    release = null;
    function preview(target) {
      tabs.forEach((button, i) =>
        button.classList.toggle("preview", i === target),
      );
    }
    bar.addEventListener("pointerdown", (e) => {
      if (!e.isPrimary || e.button !== 0 || drag) return;
      const first = tabs[0].getBoundingClientRect();
      const barRect = bar.getBoundingClientRect();
      drag = {
        id: e.pointerId,
        origin: e.clientX,
        y: e.clientY,
        left: barRect.left + 5,
        width: (barRect.width - 10) / tabs.length,
        height: first.height,
        active: false,
        lastX: e.clientX,
        lastTime: e.timeStamp,
      };
    });
    bar.addEventListener("pointermove", (e) => {
      if (!drag || e.pointerId !== drag.id) return;
      if (!drag.active) {
        if (Math.abs(e.clientX - drag.origin) < 7) return;
        drag.active = true;
        bar.setPointerCapture(e.pointerId);
        bar.classList.add("dragging");
        spring?.cancel();
        lens.style.opacity = "1";
      }
      const x = (e.clientX - drag.left) / drag.width - 0.5;
      const slot = Math.max(0, Math.min(tabs.length - 1, x));
      const target = Math.round(slot);
      if (target !== drag.target) preview(target);
      drag.target = target;
      const speed =
        (e.clientX - drag.lastX) / Math.max(8, e.timeStamp - drag.lastTime);
      drag.lastX = e.clientX;
      drag.lastTime = e.timeStamp;
      const stretch = Math.min(0.18, Math.abs(speed) * 0.1);
      const dy = Math.max(-4, Math.min(4, (e.clientY - drag.y) * 0.11));
      drag.slot = slot;
      drag.pose =
        reduced.matches || document.body.classList.contains("reduced")
          ? pose(target)
          : pose(slot, 1.06 + stretch, 1.08 - stretch, dy);
      lens.style.transform = drag.pose;
      if (!(reduced.matches || document.body.classList.contains("reduced")))
        lens.style.setProperty(
          "--shine",
          Math.max(8, Math.min(92, 50 - speed * 20)) + "%",
        );
      schedule();
    });
    function finish(e) {
      if (!drag || drag.id !== e.pointerId) return;
      const last = drag;
      drag = null;
      if (!last.active) return;
      bar.classList.remove("dragging");
      preview(-1);
      lens.style.removeProperty("--shine");
      const origin = { slot: last.slot, pose: last.pose, drag: true };
      if (
        e.type === "pointerup" &&
        Math.abs(e.clientY - last.y) < last.height * 1.7 &&
        last.target !== index
      ) {
        release = origin;
        go(last.target);
      } else {
        lens.style.opacity = searching ? "0" : "1";
        settle(origin, selected);
      }
    }
    for (const name of ["pointerup", "pointercancel", "lostpointercapture"])
      bar.addEventListener(name, finish);
  };
})();
