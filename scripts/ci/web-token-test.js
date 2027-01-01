#!/usr/bin/env node
// The API token box: runs the real token.js controller against a fake server and clock, with no
// browser and no packages to install.
//
//   node scripts/ci/web-token-test.js
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');

const webDir = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'web');
const Token = require(path.join(webDir, 'token.js'));

const T1 = 'a'.repeat(64);
const T2 = 'b'.repeat(64);

function setup(initial = false) {
    const timers = new Map();
    let next = 1;
    const state = { exists: initial, tokens: [T1, T2] };
    const calls = [];
    const views = [];
    const reports = [];
    const copied = [];
    let unauthorized = 0;
    let failure = null;
    const respond = (status, body) => Promise.resolve({ status, ok: status >= 200 && status < 300, json: () => Promise.resolve(body) });
    const env = {
        fetch(url, options) {
            const method = (options && options.method) || 'GET';
            calls.push(method + ' ' + url);
            if (failure) { const f = failure; failure = null; return respond(f.status, f.body); }
            if (url === '/api/token') return respond(200, { exists: state.exists });
            if (url === '/api/token/regenerate') { state.exists = true; return respond(200, { success: true, message: 'ok', token: state.tokens.shift() }); }
            if (url === '/api/token/revoke') { state.exists = false; return respond(200, { success: true, message: 'ok' }); }
            return respond(404, { success: false, message: 'Not found' });
        },
        render(view) { views.push(view); },
        report(message, kind) { reports.push({ message, kind }); },
        copyText(text) { copied.push(text); return Promise.resolve(); },
        setTimeout(fn, ms) { const id = next++; timers.set(id, { fn, ms }); return id; },
        clearTimeout(id) { timers.delete(id); },
        onUnauthorized() { unauthorized++; }
    };
    const controller = Token.createController(env);
    return {
        controller, calls, reports, copied,
        last: () => views[views.length - 1],
        fire() { for (const [id, t] of [...timers]) { timers.delete(id); t.fn(); } },
        fail(status, body) { failure = { status, body }; },
        unauthorized: () => unauthorized,
        views
    };
}

test('refresh reads whether a token exists and never a token', async () => {
    const s = setup(true);
    await s.controller.refresh();
    assert.equal(s.last().exists, true);
    assert.equal(s.last().token, null);
});

test('the first token is made at once and shown', async () => {
    const s = setup(false);
    await s.controller.refresh();
    await s.controller.make();
    assert.deepEqual(s.calls, ['GET /api/token', 'POST /api/token/regenerate']);
    assert.equal(s.last().token, T1);
    assert.equal(s.last().exists, true);
    assert.match(s.reports.at(-1).message, /shown only once/);
});

test('replacing a token needs a second press, and the arm times out', async () => {
    const s = setup(true);
    await s.controller.refresh();
    await s.controller.make();
    assert.equal(s.last().armed, 'replace');
    assert.ok(!s.calls.includes('POST /api/token/regenerate'));
    s.fire();
    assert.equal(s.last().armed, null);
    await s.controller.make();
    await s.controller.make();
    assert.ok(s.calls.includes('POST /api/token/regenerate'));
    assert.equal(s.last().token, T1);
});

test('remove needs a second press and drops the shown token', async () => {
    const s = setup(false);
    await s.controller.refresh();
    await s.controller.make();
    await s.controller.revoke();
    assert.equal(s.last().armed, 'revoke');
    await s.controller.revoke();
    assert.ok(s.calls.includes('POST /api/token/revoke'));
    assert.equal(s.last().exists, false);
    assert.equal(s.last().token, null);
});

test('remove does nothing when there is no token', async () => {
    const s = setup(false);
    await s.controller.refresh();
    assert.equal(await s.controller.revoke(), false);
    assert.ok(!s.calls.some((c) => c.includes('revoke')));
});

test('copy sends the shown token to the clipboard; hide and leaving the page drop it', async () => {
    const s = setup(false);
    await s.controller.refresh();
    await s.controller.make();
    await s.controller.copy();
    assert.deepEqual(s.copied, [T1]);
    await s.controller.hide();
    assert.equal(s.last().token, null);
    assert.equal(await s.controller.copy(), false);
    await s.controller.make();
    await s.controller.make();
    s.controller.clearSecrets();
    assert.equal(s.last().token, null);
});

test('a malformed token answer is an error and nothing is shown', async () => {
    const s = setup(false);
    await s.controller.refresh();
    s.fail(200, { success: true, token: 'short' });
    await s.controller.make();
    assert.equal(s.last().token, null);
    assert.equal(s.reports.at(-1).kind, 'error');
});

test('a 401 goes to the sign-in page', async () => {
    const s = setup(false);
    s.fail(401, {});
    await s.controller.refresh();
    assert.equal(s.unauthorized(), 1);
});

test('no message ever holds the token', async () => {
    const s = setup(false);
    await s.controller.refresh();
    await s.controller.make();
    await s.controller.copy();
    for (const r of s.reports) assert.ok(!r.message.includes(T1));
});
