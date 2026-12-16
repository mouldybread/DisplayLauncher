#!/usr/bin/env node
'use strict';
// Web page test (#31): runs the control panel's app.js against a small fake page and a fake
// clock, with no browser and no packages to install. It checks that the page keeps its app list
// current by polling /api/apps, which is what shows an install or removal made on the device.
//
//   node scripts/ci/web-app-test.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const APP_JS = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web', 'app.js');
const POLL_MS = 5000;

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
        this.classList = { toggle: (name, force) => { if (name === 'hidden') this.hiddenClass = force; } };
        this.replaceCount = 0;
    }
    appendChild(child) { this.children.push(child); return child; }
    append(...children) { children.forEach((child) => this.children.push(child)); }
    replaceChildren(...children) { this.children = children; this.replaceCount += 1; }
    addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
}

const app = (name, packageName) => ({ name, packageName });
const ALPHA = app('Alpha', 'com.example.alpha');
const BETA = app('Beta', 'com.example.beta');
const GAMMA = app('Gamma', 'com.example.gamma');
const GAMMA_TWO = app('Gamma Two', 'com.example.gamma2');

// The page: elements by id, a clock the test moves by hand, and a server whose app list the test sets.
const elements = {};
const documentListeners = {};
const doc = {
    hidden: false,
    getElementById: (id) => (elements[id] = elements[id] || new Element('div')),
    createElement: (tag) => new Element(tag),
    addEventListener: (type, fn) => { (documentListeners[type] = documentListeners[type] || []).push(fn); },
};

let now = 0;
let nextTimerId = 1;
let timers = [];
const clock = {
    setTimeout: (fn, ms) => { const id = nextTimerId++; timers.push({ id, at: now + ms, fn, every: 0 }); return id; },
    setInterval: (fn, ms) => { const id = nextTimerId++; timers.push({ id, at: now + ms, fn, every: ms }); return id; },
    clearTimeout: (id) => { timers = timers.filter((t) => t.id !== id); },
    clearInterval: (id) => { timers = timers.filter((t) => t.id !== id); },
};

const flush = async () => { for (let i = 0; i < 5; i++) await new Promise((resolve) => setImmediate(resolve)); };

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

const server = { apps: [], appRequests: 0, mode: 'ok', remote: false };
const reply = (body) => ({ ok: true, status: 200, text: async () => body, json: async () => JSON.parse(body) });

async function fakeFetch(url) {
    if (url === '/api/settings') return reply(JSON.stringify({ remotePackageOps: server.remote }));
    if (url === '/api/apps') {
        server.appRequests += 1;
        if (server.mode === 'down') throw new Error('network down');
        if (server.mode === 'error') return { ok: false, status: 500, text: async () => '{}', json: async () => ({}) };
        return reply(JSON.stringify(server.apps));
    }
    return reply('{}');
}

const context = vm.createContext({
    document: doc,
    window: { location: { replace() {} } },
    console,
    confirm: () => true,
    FormData: class {},
    dlFetch: fakeFetch,
    fetch: fakeFetch,
    ...clock,
});

const listed = () => elements.appList.children
    .filter((item) => item.className === 'app-item')
    .map((item) => item.children[0].children[1].textContent);
const redraws = () => elements.appList.replaceCount;
// The buttons of each row: Launch, and Uninstall while Remote install is on.
const buttonCounts = () => elements.appList.children.map((item) => item.children[1].children.length);

async function main() {
    server.apps = [ALPHA, BETA];
    vm.runInContext(fs.readFileSync(APP_JS, 'utf8'), context, { filename: 'app.js' });
    await flush();
    assert.deepStrictEqual(listed(), ['com.example.alpha', 'com.example.beta'], 'the first load shows the apps');

    // Each row carries the app's icon, read from the device. The style sheet puts it at the left.
    const icons = elements.appList.children.map((item) => item.children.find((child) => /\bapp-icon\b/.test(child.className)));
    assert.ok(icons.every(Boolean), 'every app row has an icon');
    assert.deepStrictEqual(icons.map((icon) => icon.src),
        ['/api/icon?package=com.example.alpha', '/api/icon?package=com.example.beta'], 'each icon is read by package name');
    assert.ok(icons.every((icon) => icon.alt === ''), 'the icons are decoration, so they have no text');

    server.apps = [ALPHA, BETA, GAMMA];
    await advance(POLL_MS);
    assert.deepStrictEqual(listed(), ['com.example.alpha', 'com.example.beta', 'com.example.gamma'],
        'an app that was installed shows up without a reload');

    server.apps = [ALPHA, GAMMA];
    await advance(POLL_MS);
    assert.deepStrictEqual(listed(), ['com.example.alpha', 'com.example.gamma'],
        'an app that was removed disappears without a reload');

    const before = redraws();
    await advance(POLL_MS * 3);
    assert.strictEqual(redraws(), before, 'an unchanged list is not redrawn');

    // Remote install is switched on the device, not on the page. The page follows it by itself.
    assert.strictEqual(elements.uploadSection.hiddenClass, true, 'Install APK is hidden while Remote install is off');
    assert.deepStrictEqual(buttonCounts(), [1, 1], 'no Uninstall buttons while Remote install is off');
    server.remote = true;
    await advance(POLL_MS);
    assert.strictEqual(elements.uploadSection.hiddenClass, false, 'Install APK shows when Remote install is turned on, without a reload');
    assert.deepStrictEqual(buttonCounts(), [2, 2], 'Uninstall buttons show when Remote install is turned on, without a reload');
    server.remote = false;
    await advance(POLL_MS);
    assert.strictEqual(elements.uploadSection.hiddenClass, true, 'Install APK hides when Remote install is turned off');
    assert.deepStrictEqual(buttonCounts(), [1, 1], 'Uninstall buttons go away when Remote install is turned off');

    server.mode = 'down';
    await advance(POLL_MS);
    server.mode = 'error';
    await advance(POLL_MS);
    server.mode = 'ok';
    assert.deepStrictEqual(listed(), ['com.example.alpha', 'com.example.gamma'], 'a failed read keeps the last list');

    doc.hidden = true;
    server.apps = [ALPHA];
    const hiddenRequests = server.appRequests;
    await advance(POLL_MS * 2);
    assert.strictEqual(server.appRequests, hiddenRequests, 'a hidden tab does not poll');
    assert.deepStrictEqual(listed(), ['com.example.alpha', 'com.example.gamma'], 'a hidden tab keeps its list');
    doc.hidden = false;
    (documentListeners.visibilitychange || []).forEach((fn) => fn());
    await flush();
    assert.deepStrictEqual(listed(), ['com.example.alpha'], 'the list is refreshed as soon as the tab is visible again');

    elements.searchBox.value = 'gamma';
    elements.searchBox.listeners.input.forEach((fn) => fn());
    assert.deepStrictEqual(listed(), [], 'the search box filters the list');
    server.apps = [ALPHA, GAMMA, GAMMA_TWO];
    await advance(POLL_MS);
    assert.deepStrictEqual(listed(), ['com.example.gamma', 'com.example.gamma2'], 'a refresh keeps the search filter');

    console.log('All web page checks passed');
}

main().catch((error) => {
    console.error('FAIL ' + (error && error.message ? error.message : error));
    process.exit(1);
});
