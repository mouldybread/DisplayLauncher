#!/usr/bin/env node
'use strict';
// Snapshot of the web control panel for the README: the real index.html, style.css and app.js from
// the app's assets, served to headless Chromium together with a fake device that answers with fixed
// example apps. The picture is drawn twice, once with the dark theme and once with the light theme,
// and each is the same on every run, apart from fonts, so the same runner (the GUI snapshot
// workflow) always gives the same files.
//
// Needs Playwright, which is not a dependency of the app and is not saved in the repository:
//
//   npm install --no-save playwright@1.66.0
//   npx playwright install chromium
//   node scripts/ci/gui-snapshot.js [output folder]
//
// The default output folder is docs/images. It gets web-panel-dark.png and web-panel-light.png.

const fs = require('fs');
const http = require('http');
const path = require('path');
const { chromium } = require('playwright');

const ROOT = path.join(__dirname, '..', '..');
const WEB = path.join(ROOT, 'app', 'src', 'main', 'assets', 'web');
const OUT_DIR = path.resolve(process.argv[2] || path.join(ROOT, 'docs', 'images'));

const THEMES = ['dark', 'light'];
// The container is 900 px wide and the page has 20 px of padding on each side.
const WIDTH = 940;
const SCALE = 2;
// The status bar shows when the list was last read. A fixed text keeps the picture the same on every run.
const UPDATED = 'Updated 12:00:00';

// Example apps, in the order the device lists them. The letters and colours draw their icons.
const APPS = [
    { name: 'Chrome', packageName: 'com.android.chrome', color: '#1a73e8', letter: 'C' },
    { name: 'Home Assistant', packageName: 'io.homeassistant.companion.android', color: '#0e9bd8', letter: 'H' },
    { name: 'Kodi', packageName: 'org.xbmc.kodi', color: '#7c3aed', letter: 'K' },
    { name: 'Photo Frame', packageName: 'com.example.photoframe', color: '#d9480f', letter: 'P' },
    { name: 'Stream Viewer', packageName: 'com.tpn.streamviewer', color: '#2f9e44', letter: 'S' },
];
const LAUNCHED = 'Stream Viewer';
const ESPHOME_STATUS = { enabled: true, running: true, name: 'display-launcher-1a2b', port: 6054, clients: 1 };

const TYPES = {
    '.html': 'text/html; charset=utf-8',
    '.js': 'application/javascript; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.svg': 'image/svg+xml; charset=utf-8',
};

function send(res, status, type, body) {
    res.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store' });
    res.end(body);
}

function iconSvg(packageName) {
    const app = APPS.find((a) => a.packageName === packageName) || APPS[0];
    return '<svg xmlns="http://www.w3.org/2000/svg" width="96" height="96" viewBox="0 0 96 96">' +
        '<rect width="96" height="96" rx="22" fill="' + app.color + '"/>' +
        '<text x="48" y="66" font-family="Arial, Helvetica, sans-serif" font-size="52" font-weight="700" ' +
        'text-anchor="middle" fill="#ffffff">' + app.letter + '</text></svg>';
}

const JSON_TYPE = 'application/json';

function handle(req, res) {
    const url = new URL(req.url, 'http://localhost');
    const route = url.pathname;
    if (req.method === 'POST') {
        req.resume();
        req.on('end', () => {
            if (route === '/api/launch') return send(res, 200, JSON_TYPE, JSON.stringify({ success: true, message: 'App launched successfully' }));
            return send(res, 200, JSON_TYPE, JSON.stringify({ success: true, message: 'ok' }));
        });
        return;
    }
    if (route === '/api/apps') {
        return send(res, 200, JSON_TYPE, JSON.stringify(APPS.map((a) => ({ name: a.name, packageName: a.packageName }))));
    }
    if (route === '/api/settings') return send(res, 200, JSON_TYPE, JSON.stringify({ remotePackageOps: true }));
    if (route === '/api/icon') return send(res, 200, TYPES['.svg'], iconSvg(url.searchParams.get('package')));
    if (route === '/api/esphome/status') return send(res, 200, JSON_TYPE, JSON.stringify(ESPHOME_STATUS));
    if (route === '/api/token') return send(res, 200, JSON_TYPE, JSON.stringify({ exists: true }));
    if (route === '/api/health') return send(res, 200, JSON_TYPE, JSON.stringify({ success: true, message: 'Server is running' }));

    const name = route === '/' ? 'index.html' : route.slice(1);
    const file = path.join(WEB, name);
    if (!/^[A-Za-z0-9._-]+$/.test(name) || !fs.existsSync(file)) return send(res, 404, 'text/plain', 'Not Found');
    return send(res, 200, TYPES[path.extname(name)] || 'application/octet-stream', fs.readFileSync(file));
}

function listen() {
    return new Promise((resolve) => {
        const server = http.createServer(handle);
        server.listen(0, '127.0.0.1', () => resolve(server));
    });
}

async function draw(browser, base, theme, problems) {
    const context = await browser.newContext({
        viewport: { width: WIDTH, height: 2000 },
        deviceScaleFactor: SCALE,
        colorScheme: theme,
    });
    // theme.js reads this before the first paint, so the page uses this theme whatever the browser prefers.
    await context.addInitScript((mode) => {
        try { window.localStorage.setItem('dl-theme', mode); } catch (e) { /* storage blocked */ }
    }, theme);
    const page = await context.newPage();
    page.on('pageerror', (error) => problems.push(theme + ' page error: ' + error.message));
    page.on('console', (message) => { if (message.type() === 'error') problems.push(theme + ' console: ' + message.text()); });

    await page.goto(base + '/');
    await page.waitForSelector('.app-item');
    await page.waitForFunction(() => document.getElementById('connection-state').className === 'conn conn-connected');
    const applied = await page.evaluate(() => document.documentElement.getAttribute('data-theme'));
    if (applied !== theme) throw new Error('The page used the theme "' + applied + '", not "' + theme + '"');

    // Open the ESPHome Impersonation box, then launch one app so the status bar shows a message.
    await page.click('#esphomeBtn');
    await page.waitForFunction(() => document.getElementById('esphomeState').textContent === 'On, running');
    await page.locator('.app-item', { hasText: LAUNCHED }).locator('.launch-btn').click();
    await page.waitForFunction((text) => document.getElementById('status-message').textContent === text, 'Launched ' + LAUNCHED);
    await page.waitForFunction(() => Array.from(document.images).every((img) => img.complete && img.naturalWidth > 0));

    // Move the pointer away so no button is drawn in its hover state, and let the transitions end.
    await page.mouse.move(0, 0);
    await page.waitForTimeout(600);
    await page.evaluate((text) => { document.getElementById('last-refresh').textContent = text; }, UPDATED);

    const bottom = await page.evaluate(() => document.querySelector('.container').getBoundingClientRect().bottom + window.scrollY);
    const out = path.join(OUT_DIR, 'web-panel-' + theme + '.png');
    await page.screenshot({
        path: out,
        clip: { x: 0, y: 0, width: WIDTH, height: Math.ceil(bottom) + 20 },
        animations: 'disabled',
    });
    await context.close();
    console.log('Wrote ' + out + ' (' + fs.statSync(out).size + ' bytes)');
}

async function main() {
    const server = await listen();
    const base = 'http://127.0.0.1:' + server.address().port;
    const browser = await chromium.launch();
    const problems = [];
    try {
        fs.mkdirSync(OUT_DIR, { recursive: true });
        for (const theme of THEMES) {
            await draw(browser, base, theme, problems);
        }
    } finally {
        await browser.close();
        server.close();
    }
    if (problems.length > 0) {
        console.error(problems.join('\n'));
        throw new Error('The page reported errors while it was drawn');
    }
}

main().catch((error) => {
    console.error('FAIL ' + (error && error.message ? error.message : error));
    process.exit(1);
});
