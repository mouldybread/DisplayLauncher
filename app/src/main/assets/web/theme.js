'use strict';
// Day/night theme for the control panel and the login page. The saved choice is applied while the
// page head loads, before the first paint, so there is no flash of the wrong theme. The page
// buttons are wired once the document is ready. Served from /theme.js because the content
// security policy allows scripts from this server only, never inline ones.
(function () {
    var KEY = 'dl-theme';
    var MODES = ['auto', 'light', 'dark'];
    var LABELS = { auto: 'Auto', light: 'Light', dark: 'Dark' };
    var SVG_NS = 'http://www.w3.org/2000/svg';
    // Vector icons on a 24 by 24 grid. A shape with line: true is drawn as a line, not filled.
    var ICONS = {
        auto: [
            { d: 'M12 3a9 9 0 1 0 0 18a9 9 0 0 0 0-18ZM12 5a7 7 0 1 1 0 14a7 7 0 0 1 0-14Z', evenodd: true },
            { d: 'M12 5a7 7 0 0 1 0 14Z' }
        ],
        light: [
            { d: 'M12 8a4 4 0 1 0 0 8a4 4 0 0 0 0-8Z' },
            { d: 'M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9L7 7M17 17l2.1 2.1M4.9 19.1L7 17M17 7l2.1-2.1', line: true }
        ],
        dark: [
            { d: 'M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5Z' }
        ]
    };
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

    function makeIcon(mode) {
        var svg = document.createElementNS(SVG_NS, 'svg');
        svg.setAttribute('class', 'icon');
        svg.setAttribute('viewBox', '0 0 24 24');
        svg.setAttribute('aria-hidden', 'true');
        ICONS[mode].forEach(function (shape) {
            var path = document.createElementNS(SVG_NS, 'path');
            path.setAttribute('d', shape.d);
            if (shape.evenodd) path.setAttribute('fill-rule', 'evenodd');
            if (shape.line) path.setAttribute('class', 'stroke');
            svg.appendChild(path);
        });
        return svg;
    }

    var current = readSaved();
    apply(current);

    function wire() {
        var button = document.getElementById('themeToggle');
        if (!button) return;
        function show() {
            var label = document.createElement('span');
            label.textContent = LABELS[current];
            button.replaceChildren(makeIcon(current), label);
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
