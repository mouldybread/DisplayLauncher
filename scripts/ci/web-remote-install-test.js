#!/usr/bin/env node
'use strict';
// Remote install button and Install APK section (CP10 of #38): runs the control panel's app.js
// against a small fake page, clock and server, and checks where the pieces sit in index.html. No
// browser and no packages to install.
//
//   node scripts/ci/web-remote-install-test.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const WEB = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web');
const APP_JS = path.join(WEB, 'app.js');
const INDEX = fs.readFileSync(path.join(WEB, 'index.html'), 'utf8');
const POLL_MS = 5000;

const app = (name, packageName) => ({ name, packageName });
const ALPHA = app('Alpha', 'com.example.alpha');
const BETA = app('Beta', 'com.example.beta');

class Element {
    constructor(tag) {
        this.tagName = tag;
        this.children = [];
        this.className = '';
        this.textContent = '';
        this.value = '';
        this.files = [];
        this.disabled = false;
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

const dark = (p) => p.el('remoteInstallBtn').classes.has('active');

const flush = async () => { for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve)); };

function makePage(options) {
    const settings = Object.assign({ ops: false, esphome: false }, options);
    const elements = {};
    const documentListeners = {};
    let now = 0;
    let nextId = 1;
    let timers = [];
    const clock = {
        setTimeout: (fn, ms) => { const id = nextId++; timers.push({ id, at: now + ms, fn, every: 0 }); return id; },
        setInterval: (fn, ms) => { const id = nextId++; timers.push({ id, at: now + ms, fn, every: ms }); return id; },
        clearTimeout: (id) => { timers = timers.filter((t) => t.id !== id); },
        clearInterval: (id) => { timers = timers.filter((t) => t.id !== id); },
    };
    const server = { ops: settings.ops, apps: [ALPHA, BETA], posts: [], mode: 'ok', settingsMode: 'ok' };
    const reply = (body, ok, status) => ({
        ok: ok !== false,
        status: status || 200,
        text: async () => JSON.stringify(body),
        json: async () => body,
    });
    async function fakeFetch(url, requestOptions) {
        if (url === '/api/settings') {
            if (server.settingsMode === 'error') return reply({}, false, 500);
            return reply({ remotePackageOps: server.ops });
        }
        if (url === '/api/apps') return reply(server.apps);
        if (url === '/api/remote-install') {
            const payload = JSON.parse(requestOptions.body);
            server.posts.push({ method: requestOptions.method, payload });
            if (server.mode === 'down') throw new Error('network down');
            if (server.mode === 'error') return reply({ success: false, message: 'Boom' }, false, 500);
            server.ops = payload.enabled === true;
            return reply({
                success: true,
                message: payload.enabled ? 'Remote install turned on' : 'Remote install turned off',
                remotePackageOps: server.ops,
            });
        }
        return reply({});
    }
    const page = {
        elements, server, confirms: [], confirmAnswer: true,
        el: (id) => (elements[id] = elements[id] || new Element('div')),
        async advance(ms) {
            const end = now + ms;
            for (;;) {
                const due = timers.filter((t) => t.at <= end).sort((a, b) => a.at - b.at)[0];
                if (!due) break;
                now = due.at;
                if (due.every) due.at += due.every; else timers = timers.filter((t) => t !== due);
                due.fn();
                await flush();
            }
            now = end;
        },
        async click(id) { page.el(id).click(); await flush(); },
        text: (id) => page.el(id).textContent,
        items: () => page.el('appList').children.filter((item) => item.className === 'app-item'),
        uninstallButtons: () => page.items().filter((item) => item.children[1].children.some((b) => b.textContent === 'Uninstall')).length,
    };
    const doc = {
        hidden: false,
        getElementById: (id) => page.el(id),
        createElement: (tag) => new Element(tag),
        addEventListener: (type, fn) => { (documentListeners[type] = documentListeners[type] || []).push(fn); },
    };
    const context = vm.createContext({
        document: doc,
        window: { location: { replace() {} }, addEventListener() {}, DlEsphome: settings.esphome ? stubEsphome() : undefined },
        console,
        confirm: (message) => { page.confirms.push(message); return page.confirmAnswer; },
        FormData: class {},
        dlFetch: fakeFetch,
        fetch: fakeFetch,
        ...clock,
    });
    page.load = async () => {
        vm.runInContext(fs.readFileSync(APP_JS, 'utf8'), context, { filename: 'app.js' });
        await flush();
    };
    return page;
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
    await check('index.html: the Remote install button is in the header, next to the ESPHome button', async () => {
        const header = INDEX.slice(INDEX.indexOf('class="header-actions"'));
        assert.ok(/id="remoteInstallBtn"[^>]*>[^<]*<\/button>\s*<button[^>]*id="esphomeBtn"/.test(header),
            'the Remote install button must come right before the ESPHome button');
        assert.ok(/id="remoteInstallBtn"[^>]*>Remote Install<\/button>/.test(header), 'the label must be Remote Install');
    });

    await check('index.html: Install APK is below the app list and above the ESPHome box', async () => {
        const at = (needle) => { const i = INDEX.indexOf(needle); assert.ok(i >= 0, needle + ' is missing'); return i; };
        assert.ok(at('id="appList"') < at('id="uploadSection"'), 'Install APK must come after the app list');
        assert.ok(at('id="uploadSection"') < at('id="esphomeBox"'), 'Install APK must come before the ESPHome box');
        assert.ok(at('id="searchBox"') < at('id="appList"'));
    });

    await check('with Remote install off the button is not dark and Install APK and Uninstall are hidden', async () => {
        const p = makePage();
        await p.load();
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.el('uploadSection').hiddenClass, true);
        assert.strictEqual(p.items().length, 2);
        assert.strictEqual(p.uninstallButtons(), 0);
        assert.strictEqual(p.server.posts.length, 0);
    });

    await check('with Remote install on at load the button is dark and Install APK and Uninstall show', async () => {
        const p = makePage({ ops: true });
        await p.load();
        assert.strictEqual(dark(p), true, 'the button must be dark while Remote install is on');
        assert.strictEqual(p.el('uploadSection').hiddenClass, false);
        assert.strictEqual(p.uninstallButtons(), 2);
    });

    await check('turning it on asks first, and a refusal sends nothing', async () => {
        const p = makePage();
        await p.load();
        p.confirmAnswer = false;
        await p.click('remoteInstallBtn');
        assert.strictEqual(p.confirms.length, 1);
        assert.strictEqual(p.server.posts.length, 0);
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.el('uploadSection').hiddenClass, true);
    });

    await check('turning it on posts enabled true, then shows Install APK and the Uninstall buttons at once', async () => {
        const p = makePage();
        await p.load();
        await p.click('remoteInstallBtn');
        assert.deepStrictEqual(p.server.posts, [{ method: 'POST', payload: { enabled: true } }]);
        assert.strictEqual(dark(p), true, 'the button must be dark while Remote install is on');
        assert.strictEqual(p.el('uploadSection').hiddenClass, false);
        assert.strictEqual(p.uninstallButtons(), 2);
        assert.strictEqual(p.el('message').className, 'message success');
        assert.strictEqual(p.text('message'), 'Remote install turned on');
        assert.strictEqual(p.el('remoteInstallBtn').disabled, false);
    });

    await check('turning it off needs no question, posts enabled false and hides both again', async () => {
        const p = makePage({ ops: true });
        await p.load();
        await p.click('remoteInstallBtn');
        assert.strictEqual(p.confirms.length, 0, 'turning it off must not ask');
        assert.deepStrictEqual(p.server.posts, [{ method: 'POST', payload: { enabled: false } }]);
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.el('uploadSection').hiddenClass, true);
        assert.strictEqual(p.uninstallButtons(), 0);
    });

    await check('a refused or failed change leaves the setting as it was and says so', async () => {
        const p = makePage();
        await p.load();
        p.server.mode = 'error';
        await p.click('remoteInstallBtn');
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.el('uploadSection').hiddenClass, true);
        assert.strictEqual(p.el('message').className, 'message error');
        assert.strictEqual(p.text('message'), 'Boom');
        assert.strictEqual(p.el('remoteInstallBtn').disabled, false);
        p.server.mode = 'down';
        await p.click('remoteInstallBtn');
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.text('message'), 'Could not reach the device.');
        assert.strictEqual(p.el('remoteInstallBtn').disabled, false);
    });

    await check('the button is disabled while the change is on its way, and a second press does nothing', async () => {
        const p = makePage();
        await p.load();
        p.el('remoteInstallBtn').click();
        p.el('remoteInstallBtn').click();
        assert.strictEqual(p.el('remoteInstallBtn').disabled, true);
        await flush();
        assert.strictEqual(p.server.posts.length, 1);
        assert.strictEqual(p.el('remoteInstallBtn').disabled, false);
    });

    await check('a change made on the device shows within one poll, with no reload', async () => {
        const p = makePage();
        await p.load();
        p.server.ops = true;
        await p.advance(POLL_MS);
        assert.strictEqual(dark(p), true, 'the button must be dark while Remote install is on');
        assert.strictEqual(p.el('uploadSection').hiddenClass, false);
        assert.strictEqual(p.uninstallButtons(), 2);
        p.server.ops = false;
        await p.advance(POLL_MS);
        assert.strictEqual(dark(p), false, 'the button must not be dark while Remote install is off');
        assert.strictEqual(p.el('uploadSection').hiddenClass, true);
        assert.strictEqual(p.uninstallButtons(), 0);
    });

    await check('a settings read that fails changes nothing', async () => {
        const p = makePage({ ops: true });
        await p.load();
        p.server.settingsMode = 'error';
        await p.advance(POLL_MS * 2);
        assert.strictEqual(dark(p), true, 'the button must be dark while Remote install is on');
        assert.strictEqual(p.el('uploadSection').hiddenClass, false);
        assert.strictEqual(p.uninstallButtons(), 2);
    });

    await check('the label is fixed in the page: app.js never rewrites it, whatever the setting is', async () => {
        const p = makePage();
        await p.load();
        p.confirmAnswer = true;
        await p.click('remoteInstallBtn');
        await p.click('remoteInstallBtn');
        assert.strictEqual(p.text('remoteInstallBtn'), '');
    });

    await check('the ESPHome button is darker exactly while its box is open', async () => {
        const p = makePage({ esphome: true });
        await p.load();
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), false);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), true);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, false);
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), false);
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
    });

    await check('the two buttons are darkened independently', async () => {
        const p = makePage({ esphome: true, ops: true });
        await p.load();
        await p.click('esphomeBtn');
        assert.strictEqual(dark(p), true);
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), true);
        await p.click('remoteInstallBtn');
        assert.strictEqual(dark(p), false);
        assert.strictEqual(p.el('esphomeBtn').classes.has('active'), true);
    });

    if (failures > 0) {
        console.log('\n' + failures + ' check(s) failed');
        process.exit(1);
    }
    console.log('\nAll Remote install page checks passed');
}

main();
