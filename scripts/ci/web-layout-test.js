#!/usr/bin/env node
'use strict';
// Page layout and the ESPHome button (CP10 of #38): where Install APK sits in index.html, that the
// ESPHome button is darker exactly while its box is open, and that Remote install has no switch on
// the web page. It runs the control panel's app.js against a small fake page and server. No browser
// and no packages to install.
//
//   node scripts/ci/web-layout-test.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const WEB = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web');
const APP_JS = path.join(WEB, 'app.js');
const INDEX = fs.readFileSync(path.join(WEB, 'index.html'), 'utf8');

class Element {
    constructor(tag) {
        this.tagName = tag;
        this.children = [];
        this.className = '';
        this.textContent = '';
        this.value = '';
        this.files = [];
        this.listeners = {};
        this.hiddenClass = true;
        this.classes = new Set();
        this.classList = {
            toggle: (name, force) => {
                if (name === 'hidden') this.hiddenClass = force;
                if (force) this.classes.add(name); else this.classes.delete(name);
            },
        };
    }
    setAttribute() {}
    appendChild(child) { this.children.push(child); return child; }
    append(...children) { children.forEach((child) => this.children.push(child)); }
    replaceChildren(...children) { this.children = children; }
    addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
    click() { (this.listeners.click || []).forEach((fn) => fn()); }
}

// A stand-in for esphome.js: app.js only calls toggle() and draws what onChange gives it. The real
// controller is tested by web-esphome-test.js.
function stubEsphome() {
    return {
        createController(deps) {
            let open = false;
            const state = () => ({ open, status: null, statusFailed: false, key: null, armed: false, busy: false, message: null });
            const noop = () => {};
            return {
                getState: state,
                toggle() { open = !open; deps.onChange(state()); },
                toggleEnabled: noop, showKey: noop, hideKey: noop, copyKey: noop, regenerate: noop,
                pageHidden: noop, pageVisible: noop, pageHide: noop,
            };
        },
    };
}

const flush = async () => { for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve)); };

async function loadPage(options) {
    const settings = Object.assign({ ops: false }, options);
    const elements = {};
    const el = (id) => (elements[id] = elements[id] || new Element('div'));
    const reply = (body) => ({ ok: true, status: 200, text: async () => JSON.stringify(body), json: async () => body });
    const fakeFetch = async (url) => {
        if (url === '/api/settings') return reply({ remotePackageOps: settings.ops });
        if (url === '/api/apps') return reply([]);
        return reply({});
    };
    const context = vm.createContext({
        document: {
            hidden: false,
            getElementById: el,
            createElement: (tag) => new Element(tag),
            addEventListener() {},
        },
        window: { location: { replace() {} }, addEventListener() {}, DlEsphome: stubEsphome() },
        console,
        confirm: () => true,
        FormData: class {},
        dlFetch: fakeFetch,
        fetch: fakeFetch,
        setTimeout: () => 0,
        clearTimeout() {},
        setInterval: () => 0,
        clearInterval() {},
    });
    vm.runInContext(fs.readFileSync(APP_JS, 'utf8'), context, { filename: 'app.js' });
    await flush();
    return { el, click: async (id) => { el(id).click(); await flush(); } };
}

let failures = 0;
async function check(label, fn) {
    try {
        await fn();
        console.log('PASS  ' + label);
    } catch (error) {
        failures += 1;
        console.log('FAIL  ' + label + ': ' + (error && error.message ? error.message : error));
    }
}

async function main() {
    await check('index.html: Install APK is below the app list and above the ESPHome box', async () => {
        const at = (needle) => { const i = INDEX.indexOf(needle); assert.ok(i >= 0, needle + ' is missing'); return i; };
        assert.ok(at('id="searchBox"') < at('id="appList"'), 'the search box comes before the app list');
        assert.ok(at('id="appList"') < at('id="uploadSection"'), 'Install APK must come after the app list');
        assert.ok(at('id="uploadSection"') < at('id="esphomeBox"'), 'Install APK must come before the ESPHome box');
    });

    await check('index.html: Remote install has no switch on the web page', async () => {
        assert.ok(!/remote-?install/i.test(INDEX),
            'Remote install is changed on the device only; the page must not carry a switch for it');
    });

    await check('Install APK shows only while Remote install is on', async () => {
        const off = await loadPage({ ops: false });
        assert.strictEqual(off.el('uploadSection').hiddenClass, true);
        const on = await loadPage({ ops: true });
        assert.strictEqual(on.el('uploadSection').hiddenClass, false);
    });

    await check('the ESPHome button is not dark while its box is closed', async () => {
        const p = await loadPage();
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), false);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
    });

    await check('the ESPHome button is darker exactly while its box is open', async () => {
        const p = await loadPage();
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), true);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, false);
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), false);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
    });

    if (failures > 0) {
        console.log('\n' + failures + ' check(s) failed');
        process.exit(1);
    }
    console.log('\nAll layout checks passed');
}

main();
