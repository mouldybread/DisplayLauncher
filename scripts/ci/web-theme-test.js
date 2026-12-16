#!/usr/bin/env node
'use strict';
// Day/night theme test: runs the real theme.js against a small fake page and checks the
// stylesheet and the pages for the mistakes that would break the theme. No browser and no
// packages to install.
//
//   node scripts/ci/web-theme-test.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const WEB = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web');
const WEB_ASSETS_KT = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'java', 'com', 'tpn', 'displaylauncher', 'WebAssets.kt');
const read = (name) => fs.readFileSync(path.join(WEB, name), 'utf8');

let failures = 0;
function check(label, fn) {
    try {
        fn();
        console.log('PASS  ' + label);
    } catch (error) {
        failures += 1;
        console.log('FAIL  ' + label + ': ' + (error && error.message ? error.message : error));
    }
}

// ---- theme.js against a fake page ---------------------------------------------------------

// A bare element: enough for the button's label and its vector icon, which theme.js builds.
function makeNode() {
    return {
        textContent: '',
        attrs: {},
        children: [],
        setAttribute(name, value) { this.attrs[name] = value; },
        appendChild(child) { this.children.push(child); return child; },
    };
}

function loadTheme({ saved, storageBroken = false, readyState = 'complete', withButton = true }) {
    const attrs = {};
    const store = saved === undefined ? {} : { 'dl-theme': saved };
    const listeners = {};
    const button = Object.assign(makeNode(), {
        listeners: {},
        // The button text is its children's text, as in a real page.
        replaceChildren(...children) {
            this.children = children;
            this.textContent = children.map((child) => child.textContent || '').join('');
        },
        addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); },
        click() { (this.listeners.click || []).forEach((fn) => fn()); },
    });
    const document = {
        readyState,
        documentElement: {
            setAttribute(name, value) { attrs[name] = value; },
            removeAttribute(name) { delete attrs[name]; },
        },
        createElement: () => makeNode(),
        createElementNS: () => makeNode(),
        getElementById: (id) => (id === 'themeToggle' && withButton ? button : null),
        addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
    };
    const localStorage = {
        getItem(key) { if (storageBroken) throw new Error('blocked'); return key in store ? store[key] : null; },
        setItem(key, value) { if (storageBroken) throw new Error('blocked'); store[key] = String(value); },
        removeItem(key) { if (storageBroken) throw new Error('blocked'); delete store[key]; },
    };
    const context = vm.createContext({ document, window: { localStorage } });
    vm.runInContext(read('theme.js'), context, { filename: 'theme.js' });
    return { attrs, store, button, listeners };
}

check('a saved dark theme is applied before the page is ready', () => {
    const page = loadTheme({ saved: 'dark', readyState: 'loading' });
    assert.strictEqual(page.attrs['data-theme'], 'dark');
});

check('a saved light theme is applied', () => {
    assert.strictEqual(loadTheme({ saved: 'light' }).attrs['data-theme'], 'light');
});

check('with nothing saved, or an unknown value, the system setting decides', () => {
    assert.strictEqual(loadTheme({}).attrs['data-theme'], undefined);
    assert.strictEqual(loadTheme({ saved: 'purple' }).attrs['data-theme'], undefined);
});

check('the button is wired when the page has finished loading', () => {
    const page = loadTheme({ readyState: 'loading' });
    assert.strictEqual(page.button.textContent, '');
    page.listeners.DOMContentLoaded.forEach((fn) => fn());
    assert.ok(page.button.textContent.includes('Auto'));
});

check('the button cycles auto, light, dark, auto and stores each choice', () => {
    const page = loadTheme({});
    assert.ok(page.button.textContent.includes('Auto'));
    page.button.click();
    assert.strictEqual(page.attrs['data-theme'], 'light');
    assert.strictEqual(page.store['dl-theme'], 'light');
    assert.ok(page.button.textContent.includes('Light'));
    page.button.click();
    assert.strictEqual(page.attrs['data-theme'], 'dark');
    assert.strictEqual(page.store['dl-theme'], 'dark');
    assert.ok(page.button.textContent.includes('Dark'));
    page.button.click();
    assert.strictEqual(page.attrs['data-theme'], undefined);
    assert.ok(!('dl-theme' in page.store), 'auto should remove the saved choice');
    assert.ok(page.button.attrs['aria-label'].startsWith('Theme: auto'));
});

check('the button shows a vector icon before its label', () => {
    const page = loadTheme({});
    assert.strictEqual(page.button.children.length, 2);
    assert.strictEqual(page.button.children[0].attrs.class, 'icon');
    assert.ok(page.button.children[0].children.length > 0, 'the icon has shapes');
});

check('the button continues from the saved theme', () => {
    const page = loadTheme({ saved: 'dark' });
    assert.ok(page.button.textContent.includes('Dark'));
    page.button.click();
    assert.strictEqual(page.attrs['data-theme'], undefined);
});

check('blocked storage does not break the theme or the button', () => {
    const page = loadTheme({ storageBroken: true });
    assert.strictEqual(page.attrs['data-theme'], undefined);
    page.button.click();
    assert.strictEqual(page.attrs['data-theme'], 'light');
});

check('a page without the button still loads', () => {
    assert.strictEqual(loadTheme({ saved: 'dark', withButton: false }).attrs['data-theme'], 'dark');
});

// ---- style.css ------------------------------------------------------------------------------

const css = read('style.css');

function blockAfter(source, selector) {
    const start = source.indexOf(selector);
    assert.ok(start >= 0, 'selector not found: ' + selector);
    const open = source.indexOf('{', start);
    let depth = 0;
    for (let i = open; i < source.length; i++) {
        if (source[i] === '{') depth += 1;
        if (source[i] === '}') {
            depth -= 1;
            if (depth === 0) return source.slice(open + 1, i);
        }
    }
    throw new Error('unclosed block: ' + selector);
}

function variables(block) {
    const found = {};
    const pattern = /(--[a-z0-9-]+)\s*:\s*([^;]+);/g;
    let match;
    while ((match = pattern.exec(block)) !== null) found[match[1]] = match[2].trim();
    return found;
}

const light = variables(blockAfter(css, ':root {'));
const dark = variables(blockAfter(css, ':root[data-theme="dark"]'));
const media = variables(blockAfter(blockAfter(css, '@media (prefers-color-scheme: dark)'), ':root:not('));

check('every colour variable the page uses is defined', () => {
    const used = new Set([...css.matchAll(/var\((--[a-z0-9-]+)\)/g)].map((m) => m[1]));
    const missing = [...used].filter((name) => !(name in light));
    assert.deepStrictEqual(missing, []);
    assert.ok(used.size > 10, 'expected the stylesheet to use the theme variables');
});

check('the dark theme sets every variable that the light theme sets', () => {
    assert.deepStrictEqual(Object.keys(dark).sort(), Object.keys(light).sort());
});

check('the automatic dark theme matches the chosen dark theme', () => {
    assert.deepStrictEqual(media, dark);
});

check('the dark theme changes the page colours', () => {
    for (const name of ['--page-bg', '--container-bg', '--text', '--text-muted', '--surface', '--border', '--input-bg']) {
        assert.notStrictEqual(dark[name], light[name], name + ' is the same in both themes');
    }
});

check('the stylesheet has no fixed colour left outside the variable blocks', () => {
    const rest = css
        .replace(blockAfter(css, ':root {'), '')
        .replace(blockAfter(css, ':root[data-theme="dark"]'), '')
        .replace(blockAfter(css, '@media (prefers-color-scheme: dark)'), '');
    const allowed = new Set(['#ffffff']);
    const fixed = (rest.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)/g) || []).filter((c) => !allowed.has(c.toLowerCase()));
    assert.deepStrictEqual(fixed, []);
});

// ---- pages and the server ------------------------------------------------------------------

for (const page of ['index.html', 'login.html']) {
    const html = read(page);
    check(page + ' loads theme.js before the stylesheet and has the button', () => {
        const script = html.indexOf('<script src="/theme.js"></script>');
        const sheet = html.indexOf('<link rel="stylesheet" href="/style.css">');
        assert.ok(script >= 0, 'theme.js is not loaded');
        assert.ok(script < sheet, 'theme.js must come before the stylesheet');
        assert.ok(html.includes('id="themeToggle"'), 'no theme button');
        assert.ok(html.includes('<meta name="color-scheme" content="light dark">'), 'no color-scheme meta tag');
    });
    check(page + ' has no inline script or style, which the content security policy blocks', () => {
        assert.ok(!/<script(?![^>]*\bsrc=)[^>]*>/i.test(html), 'inline <script>');
        assert.ok(!/<style[\s>]/i.test(html), 'inline <style>');
        assert.ok(!/\sstyle\s*=/i.test(html), 'inline style attribute');
        assert.ok(!/\son[a-z]+\s*=/i.test(html), 'inline event handler');
    });
}

check('the server serves /theme.js without a login, because the login page needs it', () => {
    const source = fs.readFileSync(WEB_ASSETS_KT, 'utf8');
    const start = source.indexOf('val PUBLIC');
    const end = source.indexOf('val PROTECTED');
    assert.ok(start >= 0 && end > start, 'WebAssets.kt no longer has the PUBLIC and PROTECTED tables');
    const publicBlock = source.slice(start, end);
    assert.ok(publicBlock.includes('"/theme.js" to Asset("web/theme.js", MIME_JS)'), 'theme.js is not in WebAssets.PUBLIC');
});

if (failures > 0) {
    console.log('\n' + failures + ' check(s) failed');
    process.exit(1);
}
console.log('\nAll web theme checks passed');
