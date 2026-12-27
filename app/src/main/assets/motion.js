// Shared page transitions and specular touch feedback. Avoid observers on page
// images or chapter lists, which can contain thousands of nodes.
(() => {
  const main = document.querySelector("main");
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  const toast = document.querySelector("aside");
  toast?.setAttribute("role", "status");
  toast?.setAttribute("aria-live", "polite");
  let previousPage = "";
  let lastTab = 0;
  const labels = new Map([
    ["imports()", "添加漫画"],
    ["change()", "切换深浅色"],
    ["back()", "返回"],
    ["favorite()", "切换收藏"],
    ["openDownloads()", "下载管理"],
  ]);
  function enter() {
    if (document.body.classList.contains("reading")) {
      previousPage = "reader";
      return;
    }
    const header = main.querySelector("header");
    if (!header) return;
    for (const button of header.querySelectorAll(
      "button.circle:not([aria-label])",
    )) {
      const label = labels.get(button.getAttribute("onclick"));
      if (label) button.setAttribute("aria-label", label);
    }
    // ui.js rebuilds the main container on navigation and on data updates.
    // Restrict the transition to actual page changes.
    const key = view === "main" ? "tab" + tab : view;
    if (previousPage === key) return;
    const direction =
      view === "main" && previousPage.startsWith("tab")
        ? Math.sign(tab - lastTab)
        : 0;
    if (view === "main") lastTab = tab;
    previousPage = key;
    if (
      reduced.matches ||
      document.body.classList.contains("reduced") ||
      !header.animate
    )
      return;
    const targets = [
      header,
      header.nextElementSibling,
      header.nextElementSibling?.nextElementSibling,
    ];
    targets.forEach((el, i) => {
      if (!el || el.tagName === "INPUT" || el.tagName === "FORM") return;
      el.animate(
        [
          {
            opacity: 0.48,
            transform: `translate3d(${direction * 10}px,${direction ? 3 : 8}px,0)`,
          },
          { opacity: 1, transform: "translate3d(0,0,0)" },
        ],
        { duration: 230 + i * 30, easing: "cubic-bezier(.2,.72,.24,1)" },
      );
    });
  }
  new MutationObserver(enter).observe(main, { childList: true });
  let pressed = null;
  const release = () => {
    if (!pressed) return;
    pressed.classList.remove("lit");
    pressed = null;
  };
  document.addEventListener(
    "pointerdown",
    (e) => {
      if (
        !e.isPrimary ||
        e.button !== 0 ||
        reduced.matches ||
        document.body.classList.contains("reduced")
      )
        return;
      const button = e.target.closest(
        "button.circle,button.mini,button.primary,button.pill,.hero",
      );
      if (!button || button.disabled) return;
      release();
      const rect = button.getBoundingClientRect();
      button.style.setProperty("--touch-x", e.clientX - rect.left + "px");
      button.style.setProperty("--touch-y", e.clientY - rect.top + "px");
      button.classList.add("lit");
      pressed = button;
    },
    { passive: true },
  );
  for (const name of ["pointerup", "pointercancel", "blur"])
    window.addEventListener(name, release);
})();
