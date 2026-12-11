'use strict';
// Day/night theme for the control panel and the login page. The saved choice is applied while the
// page head loads, before the first paint, so there is no flash of the wrong theme. The page
// buttons are wired once the document is ready. Served from /theme.js because the content
// security policy allows scripts from this server only, never inline ones.
(function () {
    var KEY = 'dl-theme';
    var MODES = ['auto', 'light', 'dark'];
    var LABELS = { auto: '\uD83C\uDF13 Auto', light: '\u2600\uFE0F Light', dark: '\uD83C\uDF19 Dark' };
    var root = document.documentElement;

    function readSaved() {
        try {
            var saved = window.localStorage.getItem(KEY);
            return saved === 'light' || saved === 'dark' ? saved : 'auto';
        } catch (e) {
            return 'auto';
        }
    }

    function save(mode) {
        try {
            if (mode === 'auto') {
                window.localStorage.removeItem(KEY);
            } else {
                window.localStorage.setItem(KEY, mode);
            }
        } catch (e) {
            // Storage can be blocked. The theme still changes for this page view.
        }
    }

    function apply(mode) {
        if (mode === 'auto') {
            root.removeAttribute('data-theme');
        } else {
            root.setAttribute('data-theme', mode);
        }
    }

    var current = readSaved();
    apply(current);

    function wire() {
        var button = document.getElementById('themeToggle');
        if (!button) return;
        function show() {
            button.textContent = LABELS[current];
            button.setAttribute('aria-label', 'Theme: ' + current + '. Click to change.');
        }
        button.addEventListener('click', function () {
            current = MODES[(MODES.indexOf(current) + 1) % MODES.length];
            save(current);
            apply(current);
            show();
        });
        show();
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', wire);
    } else {
        wire();
    }
})();
