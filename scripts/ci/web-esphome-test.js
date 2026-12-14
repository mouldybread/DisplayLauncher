#!/usr/bin/env node
'use strict';
// ESPHome box test (CP8 of #38): runs the real esphome.js controller and the real app.js against a
// fake clock, a fake server and a small fake page, with no browser and no packages to install. It
// checks the key rules (shown for at most 60 seconds, never kept), the double press on Regenerate,
// and that the page polls the status only while the box is open.
//
//   node scripts/ci/web-esphome-test.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const WEB = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web');
const ESPHOME_JS = path.join(WEB, 'esphome.js');
const APP_JS = path.join(WEB, 'app.js');
const esphome = require(ESPHOME_JS);
const { createController } = esphome;

// The timings are written out here, not read from the module, so a change to them fails a check.
const POLL_MS = 5000;
const KEY_SHOW_MS = 60000;
const CONFIRM_MS = 3000;

const key32 = (first) => Buffer.from(Array.from({ length: 32 }, (_, i) => first + i)).toString('base64');
const KEY_ONE = key32(1);
const KEY_TWO = key32(100);

const flush = async () => { for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve)); };

// A clock the test moves by hand.
function makeClock() {
    let now = 0;
    let nextId = 1;
    let timers = [];
    const clock = {
        setTimeout: (fn, ms) => { const id = nextId++; timers.push({ id, at: now + ms, fn, every: 0 }); return id; },
        setInterval: (fn, ms) => { const id = nextId++; timers.push({ id, at: now + ms, fn, every: ms }); return id; },
        clearTimeout: (id) => { timers = timers.filter((t) => t.id !== id); },
        clearInterval: (id) => { timers = timers.filter((t) => t.id !== id); },
    };
    async function advance(ms) {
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
    }
    return { clock, advance, pending: () => timers.length };
}

// What the device does for the four routes.
function makeServer() {
    const server = {
        log: [],
        mode: 'ok',
        enabled: false,
        running: false,
        clients: 2,
        name: 'display-launcher-1a2b',
        port: 6053,
        key: KEY_ONE,
        leakKeyInStatus: false,
        status() {
            const body = { enabled: this.enabled, running: this.running, name: this.name, port: this.port, clients: this.clients };
            if (this.leakKeyInStatus) body.key = this.key;
            return body;
        },
        count(method, url) { return this.log.filter((r) => r.method === method && r.url === url).length; },
        async request(method, url, payload) {
            this.log.push({ method, url, payload });
            if (this.mode === 'down') throw new Error('network down');
            if (this.mode === 'error') return { ok: false, status: 500, body: { success: false, message: 'Boom' } };
            if (method === 'GET' && url === '/api/esphome/status') return { ok: true, status: 200, body: this.status() };
            if (method === 'POST' && url === '/api/esphome/settings') {
                this.enabled = payload.enabled === true;
                this.running = this.enabled;
                return { ok: true, status: 200, body: Object.assign({ success: true, message: 'ok' }, this.status()) };
            }
            if (method === 'GET' && url === '/api/esphome/key') return { ok: true, status: 200, body: { key: this.key } };
            if (method === 'POST' && url === '/api/esphome/regenerate-key') {
                this.key = KEY_TWO;
                return { ok: true, status: 200, body: { success: true, message: 'ok', key: this.key, disconnected: this.clients } };
            }
            return { ok: false, status: 404, body: null };
        },
    };
    return server;
}

function make(options) {
    const settings = options || {};
    const time = makeClock();
    const server = makeServer();
    const states = [];
    const copied = [];
    const controller = createController({
        request: (method, url, payload) => server.request(method, url, payload),
        copyText: async (text) => { copied.push(text); return settings.copyWorks !== false; },
        timers: time.clock,
        onChange: (state) => states.push(state),
    });
    return { controller, server, time, states, copied, state: () => controller.getState() };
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

async function controllerChecks() {
    await check('the timings are five seconds, sixty seconds and three seconds', async () => {
        assert.strictEqual(esphome.POLL_MS, 5000);
        assert.strictEqual(esphome.KEY_SHOW_MS, 60000);
        assert.strictEqual(esphome.CONFIRM_MS, 3000);
    });

    await check('a closed box asks the device for nothing', async () => {
        const t = make();
        await t.time.advance(POLL_MS * 4);
        assert.strictEqual(t.server.log.length, 0);
    });

    await check('opening the box reads the status at once and then every five seconds', async () => {
        const t = make();
        t.controller.open();
        await flush();
        assert.strictEqual(t.server.count('GET', '/api/esphome/status'), 1);
        assert.deepStrictEqual(t.state().status, { enabled: false, running: false, name: 'display-launcher-1a2b', port: 6053, clients: 2 });
        await t.time.advance(POLL_MS);
        assert.strictEqual(t.server.count('GET', '/api/esphome/status'), 2);
        await t.time.advance(POLL_MS * 2);
        assert.strictEqual(t.server.count('GET', '/api/esphome/status'), 4);
    });

    await check('closing the box stops the polling', async () => {
        const t = make();
        t.controller.open();
        await flush();
        t.controller.close();
        const before = t.server.log.length;
        await t.time.advance(POLL_MS * 4);
        assert.strictEqual(t.server.log.length, before);
        assert.strictEqual(t.state().open, false);
    });

    await check('a hidden tab stops the polling and a visible one reads the status again', async () => {
        const t = make();
        t.controller.open();
        await flush();
        t.controller.pageHidden();
        const before = t.server.log.length;
        await t.time.advance(POLL_MS * 3);
        assert.strictEqual(t.server.log.length, before, 'a hidden tab polled');
        t.controller.pageVisible();
        await flush();
        assert.strictEqual(t.server.count('GET', '/api/esphome/status'), 2);
        await t.time.advance(POLL_MS);
        assert.strictEqual(t.server.count('GET', '/api/esphome/status'), 3);
    });

    await check('a status that fails shows as failed and the polling goes on', async () => {
        const t = make();
        t.server.mode = 'down';
        t.controller.open();
        await flush();
        assert.strictEqual(t.state().statusFailed, true);
        assert.strictEqual(t.state().status, null);
        t.server.mode = 'ok';
        await t.time.advance(POLL_MS);
        assert.strictEqual(t.state().statusFailed, false);
        assert.strictEqual(t.state().status.name, 'display-launcher-1a2b');
        t.server.mode = 'error';
        await t.time.advance(POLL_MS);
        assert.strictEqual(t.state().statusFailed, true);
    });

    await check('a key in a status answer is dropped, not kept', async () => {
        const t = make();
        t.server.leakKeyInStatus = true;
        t.controller.open();
        await flush();
        assert.ok(!JSON.stringify(t.states).includes(KEY_ONE), 'the key reached the state');
        assert.strictEqual(t.state().key, null);
    });

    await check('Show reads the key, and it is cleared after sixty seconds', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.showKey();
        assert.strictEqual(t.state().key, KEY_ONE);
        await t.time.advance(KEY_SHOW_MS - 1);
        assert.strictEqual(t.state().key, KEY_ONE, 'cleared too early');
        await t.time.advance(1);
        assert.strictEqual(t.state().key, null, 'still shown after sixty seconds');
    });

    await check('Hide, closing the box, a hidden tab and pagehide each clear the key', async () => {
        for (const clear of [
            (c) => c.hideKey(),
            (c) => c.close(),
            (c) => c.pageHidden(),
            (c) => c.pageHide(),
        ]) {
            const t = make();
            t.controller.open();
            await flush();
            await t.controller.showKey();
            assert.strictEqual(t.state().key, KEY_ONE);
            clear(t.controller);
            assert.strictEqual(t.state().key, null);
        }
    });

    await check('a key that arrives after the box was hidden or closed is not shown', async () => {
        const t = make();
        t.controller.open();
        await flush();
        let release;
        const gate = new Promise((resolve) => { release = resolve; });
        const original = t.server.request.bind(t.server);
        t.server.request = async (method, url, payload) => { if (url === '/api/esphome/key') await gate; return original(method, url, payload); };
        const pending = t.controller.showKey();
        await flush();
        t.controller.pageHidden();
        release();
        await pending;
        assert.strictEqual(t.state().key, null);
    });

    await check('an answer that is not a key is refused', async () => {
        const t = make();
        t.controller.open();
        await flush();
        t.server.key = 'not a key';
        await t.controller.showKey();
        assert.strictEqual(t.state().key, null);
        assert.strictEqual(t.state().message.type, 'error');
        t.server.key = KEY_ONE.slice(0, 40);
        await t.controller.showKey();
        assert.strictEqual(t.state().key, null);
    });

    await check('Copy works without showing the key and keeps nothing', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.copyKey();
        assert.deepStrictEqual(t.copied, [KEY_ONE]);
        assert.strictEqual(t.state().key, null);
        assert.strictEqual(t.state().message.type, 'success');
        assert.ok(!JSON.stringify(t.states).includes(KEY_ONE), 'the key reached the state');
    });

    await check('Copy that fails says so and still keeps nothing', async () => {
        const t = make({ copyWorks: false });
        t.controller.open();
        await flush();
        await t.controller.copyKey();
        assert.strictEqual(t.state().message.type, 'error');
        assert.strictEqual(t.state().key, null);
        assert.ok(!JSON.stringify(t.states).includes(KEY_ONE));
    });

    await check('Copy leaves a key that is shown as it is', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.showKey();
        await t.controller.copyKey();
        assert.strictEqual(t.state().key, KEY_ONE);
    });

    await check('Regenerate needs a second press within three seconds', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.regenerate();
        assert.strictEqual(t.state().armed, true);
        assert.strictEqual(t.server.count('POST', '/api/esphome/regenerate-key'), 0);
        await t.time.advance(CONFIRM_MS - 1);
        assert.strictEqual(t.state().armed, true);
        await t.time.advance(1);
        assert.strictEqual(t.state().armed, false);
        await t.controller.regenerate();
        assert.strictEqual(t.server.count('POST', '/api/esphome/regenerate-key'), 0, 'a late second press regenerated');
        assert.strictEqual(t.state().armed, true);
    });

    await check('the second press saves a new key, shows it and says how many clients were disconnected', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.showKey();
        assert.strictEqual(t.state().key, KEY_ONE);
        await t.controller.regenerate();
        await t.controller.regenerate();
        assert.strictEqual(t.server.count('POST', '/api/esphome/regenerate-key'), 1);
        assert.strictEqual(t.state().key, KEY_TWO, 'the old key is replaced by the new one');
        assert.strictEqual(t.state().armed, false);
        assert.strictEqual(t.state().message.text, 'New key saved. 2 clients were disconnected.');
        assert.ok(!t.state().message.text.includes(KEY_TWO));
        await t.time.advance(KEY_SHOW_MS);
        assert.strictEqual(t.state().key, null, 'the new key is cleared after sixty seconds too');
    });

    await check('a failed Regenerate keeps the old state and shows the server message', async () => {
        const t = make();
        t.controller.open();
        await flush();
        t.server.mode = 'error';
        await t.controller.regenerate();
        await t.controller.regenerate();
        assert.strictEqual(t.state().key, null);
        assert.strictEqual(t.state().message.text, 'Boom');
    });

    await check('turning ESPHome on and off posts the setting and takes the status from the answer', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.toggleEnabled();
        assert.deepStrictEqual(t.server.log.filter((r) => r.url === '/api/esphome/settings').map((r) => r.payload), [{ enabled: true }]);
        assert.strictEqual(t.state().status.enabled, true);
        assert.strictEqual(t.state().status.running, true);
        assert.strictEqual(t.state().message.text, 'ESPHome turned on.');
        await t.controller.toggleEnabled();
        assert.strictEqual(t.server.log.filter((r) => r.url === '/api/esphome/settings')[1].payload.enabled, false);
        assert.strictEqual(t.state().status.enabled, false);
    });

    await check('a failed setting shows the message and leaves the status alone', async () => {
        const t = make();
        t.controller.open();
        await flush();
        t.server.mode = 'error';
        await t.controller.setEnabled(true);
        assert.strictEqual(t.state().message.text, 'Boom');
        assert.strictEqual(t.state().status.enabled, false);
        t.server.mode = 'down';
        await t.controller.setEnabled(true);
        assert.strictEqual(t.state().message.text, 'Could not reach the device.');
        assert.strictEqual(t.state().busy, false);
    });

    await check('only one action runs at a time', async () => {
        const t = make();
        t.controller.open();
        await flush();
        const first = t.controller.setEnabled(true);
        const second = t.controller.setEnabled(true);
        await Promise.all([first, second]);
        assert.strictEqual(t.server.count('POST', '/api/esphome/settings'), 1);
    });

    await check('a message goes away after a few seconds', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.setEnabled(true);
        assert.ok(t.state().message);
        await t.time.advance(4000);
        assert.strictEqual(t.state().message, null);
    });

    await check('no message ever holds a key', async () => {
        const t = make();
        t.controller.open();
        await flush();
        await t.controller.showKey();
        await t.controller.copyKey();
        await t.controller.regenerate();
        await t.controller.regenerate();
        await t.controller.setEnabled(true);
        t.server.mode = 'error';
        await t.controller.showKey();
        const texts = t.states.filter((s) => s.message).map((s) => s.message.text).join('\n');
        assert.ok(!texts.includes(KEY_ONE) && !texts.includes(KEY_TWO));
    });
}

// ---- The page: esphome.js and app.js against a small fake page --------------------------------

let selectedArea = null;

class Element {
    constructor(tag) {
        this.tagName = tag;
        this.children = [];
        this.parent = null;
        this.className = '';
        this.textContent = '';
        this.value = '';
        this.files = [];
        this.disabled = false;
        this.attrs = {};
        this.listeners = {};
        this.hiddenClass = true;
        this.classList = { toggle: (name, force) => { if (name === 'hidden') this.hiddenClass = force; } };
    }
    appendChild(child) { this.children.push(child); child.parent = this; return child; }
    append(...children) { children.forEach((child) => this.appendChild(child)); }
    replaceChildren(...children) { this.children = children; }
    addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
    setAttribute(name, value) { this.attrs[name] = value; }
    select() { selectedArea = this; }
    remove() { if (this.parent) this.parent.children = this.parent.children.filter((child) => child !== this); }
    click() { (this.listeners.click || []).forEach((fn) => fn()); }
}

function makePage(options) {
    const settings = options || {};
    const time = makeClock();
    const server = makeServer();
    const elements = {};
    const documentListeners = {};
    const windowListeners = {};
    const areas = [];
    const copied = [];
    const clipboardWrites = [];
    const body = new Element('body');
    const doc = {
        hidden: false,
        body,
        getElementById: (id) => (elements[id] = elements[id] || new Element('div')),
        createElement: (tag) => { const el = new Element(tag); if (tag === 'textarea') areas.push(el); return el; },
        addEventListener: (type, fn) => { (documentListeners[type] = documentListeners[type] || []).push(fn); },
        execCommand: (command) => {
            if (command === 'copy' && selectedArea) { copied.push(selectedArea.value); return true; }
            return false;
        },
    };
    const reply = (responseBody, ok, status) => ({
        ok: ok !== false,
        status: status || 200,
        json: async () => responseBody,
        text: async () => JSON.stringify(responseBody),
    });
    const gate = { wait: null };
    const dl = async (url, requestOptions) => {
        const method = (requestOptions && requestOptions.method) || 'GET';
        if (url === '/api/settings') return reply({ remotePackageOps: false });
        if (url === '/api/apps') return reply([]);
        if (url.startsWith('/api/esphome/')) {
            const payload = requestOptions && requestOptions.body ? JSON.parse(requestOptions.body) : undefined;
            if (gate.wait) await gate.wait;
            const result = await server.request(method, url, payload);
            return reply(result.body, result.ok, result.status);
        }
        return reply({});
    };
    const win = {
        location: { replace() {} },
        isSecureContext: settings.secure === true,
        addEventListener: (type, fn) => { (windowListeners[type] = windowListeners[type] || []).push(fn); },
    };
    const context = vm.createContext({
        document: doc,
        window: win,
        navigator: settings.secure === true ? { clipboard: { writeText: async (text) => { clipboardWrites.push(text); } } } : {},
        console,
        confirm: () => true,
        FormData: class {},
        dlFetch: dl,
        fetch: dl,
        ...time.clock,
    });
    const page = {
        time, server, elements, body, areas, copied, clipboardWrites, gate, doc,
        el: (id) => (elements[id] = elements[id] || new Element('div')),
        async load() {
            vm.runInContext(fs.readFileSync(ESPHOME_JS, 'utf8'), context, { filename: 'esphome.js' });
            vm.runInContext(fs.readFileSync(APP_JS, 'utf8'), context, { filename: 'app.js' });
            await flush();
        },
        async click(id) { page.el(id).click(); await flush(); },
        async fire(target, type) {
            const list = target === 'document' ? documentListeners : windowListeners;
            (list[type] || []).forEach((fn) => fn());
            await flush();
        },
        text: (id) => page.el(id).textContent,
    };
    return page;
}

async function pageChecks() {
    await check('the box is hidden at load and the page asks the ESPHome routes for nothing', async () => {
        const p = makePage();
        await p.load();
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
        assert.strictEqual(p.el('esphomeBtn').attrs['aria-expanded'], 'false');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
        await p.time.advance(POLL_MS * 3);
        assert.strictEqual(p.server.log.length, 0);
    });

    await check('the ESPHome button opens and closes the box, and the status is read only while it is open', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBox').hiddenClass, false);
        assert.strictEqual(p.el('esphomeBtn').attrs['aria-expanded'], 'true');
        assert.strictEqual(p.text('esphomeState'), 'Off');
        assert.strictEqual(p.text('esphomeName'), 'display-launcher-1a2b');
        assert.strictEqual(p.text('esphomePort'), '6053');
        assert.strictEqual(p.text('esphomeClients'), '2');
        assert.strictEqual(p.text('esphomeToggle'), 'Turn on');
        await p.time.advance(POLL_MS);
        assert.strictEqual(p.server.count('GET', '/api/esphome/status'), 2);
        await p.click('esphomeBtn');
        assert.strictEqual(p.el('esphomeBox').hiddenClass, true);
        assert.strictEqual(p.el('esphomeBtn').attrs['aria-expanded'], 'false');
        const before = p.server.log.length;
        await p.time.advance(POLL_MS * 3);
        assert.strictEqual(p.server.log.length, before);
    });

    await check('the switch turns ESPHome on and off and the box shows it', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeToggle');
        assert.strictEqual(p.text('esphomeState'), 'On, running');
        assert.strictEqual(p.text('esphomeToggle'), 'Turn off');
        assert.strictEqual(p.el('esphomeMessage').className, 'message success');
        await p.click('esphomeToggle');
        assert.strictEqual(p.text('esphomeState'), 'Off');
        assert.strictEqual(p.text('esphomeToggle'), 'Turn on');
    });

    await check('Show draws the key, Hide removes it, and sixty seconds remove it too', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeShow');
        assert.strictEqual(p.text('esphomeKey'), KEY_ONE);
        assert.strictEqual(p.text('esphomeShow'), 'Hide');
        await p.click('esphomeShow');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
        assert.strictEqual(p.text('esphomeShow'), 'Show');
        await p.click('esphomeShow');
        await p.time.advance(KEY_SHOW_MS);
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
    });

    await check('Copy on plain HTTP uses a hidden text area that is emptied and removed', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeCopy');
        assert.deepStrictEqual(p.copied, [KEY_ONE]);
        assert.strictEqual(p.areas.length, 1);
        assert.strictEqual(p.areas[0].value, '', 'the text area still holds the key');
        assert.strictEqual(p.body.children.length, 0, 'the text area is still in the page');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
        assert.strictEqual(p.text('esphomeMessage'), 'Key copied.');
    });

    await check('Copy in a secure page uses the clipboard and makes no text area', async () => {
        const p = makePage({ secure: true });
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeCopy');
        assert.deepStrictEqual(p.clipboardWrites, [KEY_ONE]);
        assert.strictEqual(p.areas.length, 0);
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
    });

    await check('Regenerate asks twice, then shows the new key and how many clients were disconnected', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeRegen');
        assert.strictEqual(p.text('esphomeRegen'), 'Press again to confirm');
        assert.strictEqual(p.server.count('POST', '/api/esphome/regenerate-key'), 0);
        await p.time.advance(CONFIRM_MS);
        assert.strictEqual(p.text('esphomeRegen'), 'Regenerate key');
        await p.click('esphomeRegen');
        await p.click('esphomeRegen');
        assert.strictEqual(p.server.count('POST', '/api/esphome/regenerate-key'), 1);
        assert.strictEqual(p.text('esphomeKey'), KEY_TWO);
        assert.strictEqual(p.text('esphomeMessage'), 'New key saved. 2 clients were disconnected.');
        assert.strictEqual(p.text('esphomeRegen'), 'Regenerate key');
    });

    await check('the buttons are disabled while an action is running', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        let release;
        p.gate.wait = new Promise((resolve) => { release = resolve; });
        p.el('esphomeToggle').click();
        await flush();
        assert.strictEqual(p.el('esphomeToggle').disabled, true);
        assert.strictEqual(p.el('esphomeShow').disabled, true);
        assert.strictEqual(p.el('esphomeRegen').disabled, true);
        release();
        await flush();
        assert.strictEqual(p.el('esphomeToggle').disabled, false);
    });

    await check('a hidden tab and pagehide remove the key, and a hidden tab stops the polling', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeShow');
        assert.strictEqual(p.text('esphomeKey'), KEY_ONE);
        p.doc.hidden = true;
        await p.fire('document', 'visibilitychange');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
        const before = p.server.log.length;
        await p.time.advance(POLL_MS * 3);
        assert.strictEqual(p.server.log.length, before);
        p.doc.hidden = false;
        await p.fire('document', 'visibilitychange');
        assert.ok(p.server.log.length > before, 'the status is read again when the tab is visible');

        await p.click('esphomeShow');
        assert.strictEqual(p.text('esphomeKey'), KEY_ONE);
        await p.fire('window', 'pagehide');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
    });

    await check('the key is in no element of the page except the key box while it is shown', async () => {
        const p = makePage();
        await p.load();
        await p.click('esphomeBtn');
        await p.click('esphomeShow');
        await p.click('esphomeCopy');
        await p.click('esphomeRegen');
        await p.click('esphomeRegen');
        const others = Object.keys(p.elements).filter((id) => id !== 'esphomeKey');
        for (const id of others) {
            const text = p.elements[id].textContent + ' ' + p.elements[id].className;
            assert.ok(!text.includes(KEY_ONE) && !text.includes(KEY_TWO), id + ' holds a key');
        }
        await p.click('esphomeShow');
        assert.strictEqual(p.text('esphomeKey'), 'Hidden');
    });
}

async function main() {
    await controllerChecks();
    await pageChecks();
    if (failures > 0) {
        console.log('\n' + failures + ' check(s) failed');
        process.exit(1);
    }
    console.log('\nAll ESPHome box checks passed');
}

main();
