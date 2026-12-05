(function () {
    try {
        var accent = localStorage.getItem("custom_accent_color") || localStorage.getItem("cached_accent_color");
        if (accent) document.documentElement.style.setProperty("--accent-color", accent);

        var theme = localStorage.getItem("liquidbounce_selected_theme");
        if (theme) document.documentElement.classList.add("clickgui-theme-" + theme);
    } catch (ignored) {
        // Local storage may be unavailable in a restricted browser context.
    }
})();
