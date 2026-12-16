'use strict';
(function () {
    // How often the open page re-reads the app list, so installs and removals show up without a reload.
    const APP_POLL_MS = 5000;
    // How long the first press of Uninstall waits for the second.
    const UNINSTALL_ARM_MS = 3000;
    // This many failed reads in a row change the connection from stale to unreachable.
    const UNREACHABLE_AFTER = 3;
    // What the status bar says when nothing was done yet.
    const READY = 'Ready';
    // Where this browser keeps the packages the user hid.
    const HIDDEN_KEY = 'dl-hidden-apps';
    // Fixed vector icons for the hide and show buttons. They hold no data from the device.
    const EYE_SVG = '<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path class="stroke" d="M1.5 12S5.5 5 12 5s10.5 7 10.5 7-4 7-10.5 7S1.5 12 1.5 12Z"/><circle cx="12" cy="12" r="3"/></svg>';
    const EYE_OFF_SVG = '<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path class="stroke" d="M1.5 12S5.5 5 12 5s10.5 7 10.5 7-4 7-10.5 7S1.5 12 1.5 12Z"/><circle cx="12" cy="12" r="3"/><path class="stroke" d="M3 3L21 21"/></svg>';
    const CONNECTION_LABELS = {
        connecting: 'Connecting\u2026',
        connected: '\u25CF Connected',
        stale: '\u25CF Stale: the device did not answer',
        unreachable: '\u25CF Device unreachable'
    };

    let allApps = [];
    let lastAppsJson = '';
    let packageOps = false;
    let appPollInterval;
    let armedButton = null;
    let armTimer;
    let hiddenApps = loadHidden();
    let showHidden = false;
    let connection = 'connecting';
    let failedInARow = 0;
    let lastRefresh = null;
    let shownEsphomeMessage = null;

    const appList = document.getElementById('appList');
    const revealBtn = document.getElementById('revealBtn');

    function byId(id) {
        return document.getElementById(id);
    }

    // ---- The status bar: the connection to the device and the result of the last action ----

    // Shows a message in the status bar. It stays until the next one. The kind is success, error or warn.
    function report(text, kind) {
        const node = byId('status-message');
        node.textContent = text;
        node.className = 'message' + (kind ? ' ' + kind : '');
    }

    function showMessage(type, text) {
        report(text, type);
    }

    function pad(n) {
        return n < 10 ? '0' + n : String(n);
    }

    function formatTime(date) {
        return pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
    }

    function renderConnection() {
        const node = byId('connection-state');
        node.textContent = CONNECTION_LABELS[connection];
        node.className = 'conn conn-' + connection;
        byId('last-refresh').textContent = lastRefresh ? 'Updated ' + formatTime(new Date(lastRefresh)) : '';
    }

    function markReachable() {
        failedInARow = 0;
        lastRefresh = Date.now();
        connection = 'connected';
        renderConnection();
    }

    // The last good list stays on screen. A first failure or two is stale, three in a row is unreachable.
    function markFailed() {
        failedInARow++;
        connection = failedInARow >= UNREACHABLE_AFTER ? 'unreachable' : 'stale';
        renderConnection();
    }

    function setListText(text, className) {
        appList.className = 'loading';
        appList.replaceChildren();
        const p = document.createElement('p');
        p.className = className;
        p.textContent = text;
        appList.appendChild(p);
    }

    // The hidden packages are kept in this browser only. Storage can be blocked, and then they last for this page view.
    function loadHidden() {
        try {
            const raw = window.localStorage.getItem(HIDDEN_KEY);
            const list = raw ? JSON.parse(raw) : [];
            return new Set(Array.isArray(list) ? list.filter(function (item) { return typeof item === 'string'; }) : []);
        } catch (error) {
            return new Set();
        }
    }

    function saveHidden() {
        try {
            window.localStorage.setItem(HIDDEN_KEY, JSON.stringify(Array.from(hiddenApps)));
        } catch (error) {
            // The change still holds for this page view.
        }
    }

    async function postJson(url, payload) {
        const response = await dlFetch(url, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });
        return response.json();
    }

    async function loadSettings() {
        try {
            const response = await dlFetch('/api/settings');
            const settings = await response.json();
            packageOps = settings.remotePackageOps === true;
        } catch (error) {
            packageOps = false;
        }
        document.getElementById('uploadSection').classList.toggle('hidden', !packageOps);
    }

    // Reads Remote install again, because it is changed on the device while this page is open. Shows or
    // hides the Install APK box at once and says whether the setting changed, so the list can be drawn
    // again with or without its Uninstall buttons. A failed read leaves things as they are.
    async function refreshSettings() {
        try {
            const response = await dlFetch('/api/settings');
            if (!response.ok) return false;
            const settings = await response.json();
            const enabled = settings.remotePackageOps === true;
            if (enabled === packageOps) return false;
            packageOps = enabled;
            document.getElementById('uploadSection').classList.toggle('hidden', !packageOps);
            return true;
        } catch (error) {
            return false;
        }
    }

    async function loadApps() {
        try {
            await loadSettings();
            const response = await dlFetch('/api/apps');
            if (!response.ok) throw new Error('HTTP ' + response.status);
            const text = await response.text();
            allApps = JSON.parse(text);
            lastAppsJson = text;
            markReachable();
            renderApps(filterApps());
            startAppPolling();
        } catch (error) {
            markFailed();
            setListText('Error loading apps. Server may be down.', 'error-text');
            setTimeout(loadApps, 5000);
        }
    }

    // Re-reads the setting and the list, and redraws only when one of them changed. A failed read
    // leaves the list as it is and moves the connection state in the status bar.
    async function refreshApps() {
        const settingsChanged = await refreshSettings();
        let listChanged = false;
        try {
            const response = await dlFetch('/api/apps');
            if (response.ok) {
                const text = await response.text();
                markReachable();
                if (text !== lastAppsJson) {
                    allApps = JSON.parse(text);
                    lastAppsJson = text;
                    listChanged = true;
                }
            } else {
                markFailed();
            }
        } catch (error) {
            // Keep showing the last list.
            markFailed();
        }
        if (settingsChanged || listChanged) renderApps(filterApps());
    }

    function startAppPolling() {
        if (appPollInterval) return;
        appPollInterval = setInterval(function () {
            if (!document.hidden) refreshApps();
        }, APP_POLL_MS);
        document.addEventListener('visibilitychange', function () {
            if (!document.hidden) refreshApps();
        });
    }

    function makeButton(className, label, onClick) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = className;
        button.textContent = label;
        button.addEventListener('click', onClick);
        return button;
    }

    // Puts an armed Uninstall button back to its normal look.
    function disarmUninstall() {
        clearTimeout(armTimer);
        if (armedButton) {
            armedButton.textContent = 'Uninstall';
            armedButton.classList.remove('armed');
        }
        armedButton = null;
    }

    // The first press arms the button, the second press within three seconds starts the uninstall.
    // The device still shows its own confirmation dialog, which someone has to accept there.
    function makeUninstallButton(app) {
        const button = makeButton('uninstall-btn', 'Uninstall', function () {
            if (armedButton !== button) {
                disarmUninstall();
                armedButton = button;
                button.textContent = 'Press again to confirm';
                button.classList.add('armed');
                armTimer = setTimeout(disarmUninstall, UNINSTALL_ARM_MS);
                return;
            }
            disarmUninstall();
            uninstallApp(app);
        });
        return button;
    }

    // The square button next to Uninstall. A crossed-out eye hides the app; on a hidden app, which is
    // shown greyed out while hidden apps are revealed, an open eye shows it again.
    function makeVisibilityButton(app, isHidden) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'hide-btn';
        button.innerHTML = isHidden ? EYE_SVG : EYE_OFF_SVG;
        const label = (isHidden ? 'Show ' : 'Hide ') + app.name;
        button.setAttribute('aria-label', label);
        button.setAttribute('title', label);
        button.addEventListener('click', function () {
            if (isHidden) {
                hiddenApps.delete(app.packageName);
            } else {
                hiddenApps.add(app.packageName);
            }
            saveHidden();
            renderApps(filterApps());
        });
        return button;
    }

    // The app's icon, drawn at the left of its row (the style sheet moves it there). An app with no
    // icon, or an icon that fails to load, gets a plain square so the rows stay lined up.
    function makeIcon(app) {
        const icon = document.createElement('img');
        icon.className = 'app-icon';
        icon.alt = '';
        icon.width = 44;
        icon.height = 44;
        icon.loading = 'lazy';
        icon.src = '/api/icon?package=' + encodeURIComponent(app.packageName);
        icon.addEventListener('error', function () {
            const blank = document.createElement('div');
            blank.className = 'app-icon placeholder';
            icon.replaceWith(blank);
        });
        return icon;
    }

    function renderApps(apps) {
        armedButton = null;
        clearTimeout(armTimer);
        if (apps.length === 0) {
            const allHidden = !showHidden && hiddenApps.size > 0 && allApps.length > 0;
            setListText(allHidden ? 'No apps to show. Use the eye button by the search box to show hidden apps.' : 'No apps found', 'empty');
            return;
        }
        appList.className = 'app-list';
        appList.replaceChildren();
        apps.forEach(function (app) {
            const isHidden = hiddenApps.has(app.packageName);
            const item = document.createElement('div');
            item.className = isHidden ? 'app-item app-hidden' : 'app-item';

            const info = document.createElement('div');
            info.className = 'app-info';
            const name = document.createElement('h3');
            name.textContent = app.name;
            const pkg = document.createElement('p');
            pkg.textContent = app.packageName;
            info.append(name, pkg);

            const actions = document.createElement('div');
            actions.className = 'app-actions';
            actions.appendChild(makeButton('launch-btn', 'Launch', function () { launchApp(app); }));
            if (packageOps) {
                actions.appendChild(makeUninstallButton(app));
            }
            actions.appendChild(makeVisibilityButton(app, isHidden));

            // The info block stays first in the markup; the icon is placed before it by the style sheet.
            item.append(info, actions, makeIcon(app));
            appList.appendChild(item);
        });
    }

    async function launchApp(app) {
        try {
            const result = await postJson('/api/launch', { packageName: app.packageName });
            showMessage(result.success ? 'success' : 'error', result.success ? 'Launched ' + app.name : result.message);
        } catch (error) {
            showMessage('error', 'Failed to launch app. Server may be down.');
        }
    }

    async function uninstallApp(app) {
        try {
            const result = await postJson('/api/uninstall', { packageName: app.packageName });
            showMessage(result.success ? 'success' : 'error', result.message);
            // The dialog is only open on the device. The polling above picks the change up once it is confirmed.
            if (result.success) setTimeout(refreshApps, 2000);
        } catch (error) {
            showMessage('error', 'Failed to uninstall app. Server may be down.');
        }
    }

    async function uploadApk() {
        const fileInput = document.getElementById('apkFile');
        if (!fileInput.files.length) {
            showMessage('error', 'Please select an APK file');
            return;
        }
        report('Uploading APK...', '');
        const formData = new FormData();
        formData.append('file', fileInput.files[0]);
        try {
            const response = await dlFetch('/api/upload-apk', { method: 'POST', body: formData });
            const result = await response.json();
            showMessage(result.success ? 'success' : 'error', result.message);
            if (result.success) {
                fileInput.value = '';
                setTimeout(refreshApps, 3000);
            }
        } catch (error) {
            showMessage('error', 'Failed to upload APK. Server may be down.');
        }
    }

    // Hidden apps are left out unless the eye button beside the search box has revealed them.
    function filterApps() {
        const query = document.getElementById('searchBox').value.toLowerCase();
        return allApps.filter(function (app) {
            if (!showHidden && hiddenApps.has(app.packageName)) return false;
            return app.name.toLowerCase().includes(query) || app.packageName.toLowerCase().includes(query);
        });
    }

    function drawRevealButton() {
        const label = showHidden ? 'Hide the hidden apps again' : 'Show hidden apps';
        revealBtn.classList.toggle('active', showHidden);
        revealBtn.setAttribute('aria-pressed', showHidden ? 'true' : 'false');
        revealBtn.setAttribute('aria-label', label);
        revealBtn.setAttribute('title', label);
    }

    // ---- ESPHome box (CP8 of #38) -----------------------------------------------------------
    // The logic is in esphome.js (window.DlEsphome); this part reads and draws the box. Without
    // that script the page has no ESPHome box logic and the button does nothing.

    async function esphomeRequest(method, url, payload) {
        const options = { method: method };
        if (payload !== undefined) {
            options.headers = { 'Content-Type': 'application/json' };
            options.body = JSON.stringify(payload);
        }
        const response = await dlFetch(url, options);
        let body = null;
        try {
            body = await response.json();
        } catch (error) {
            body = null;
        }
        return { ok: response.ok, status: response.status, body: body };
    }

    // The page is served over plain HTTP, where navigator.clipboard does not exist, so the fallback
    // is a hidden text area and the copy command. The text area is emptied and removed at once.
    async function esphomeCopy(text) {
        if (window.isSecureContext && navigator.clipboard && navigator.clipboard.writeText) {
            try {
                await navigator.clipboard.writeText(text);
                return true;
            } catch (error) {
                // Fall back to the copy command.
            }
        }
        const area = document.createElement('textarea');
        area.value = text;
        area.setAttribute('readonly', '');
        area.className = 'clip-area';
        document.body.appendChild(area);
        area.select();
        let copied = false;
        try {
            copied = document.execCommand('copy');
        } catch (error) {
            copied = false;
        }
        area.value = '';
        area.remove();
        return copied;
    }

    // The ESPHome controller keeps its own message for a few seconds. It is shown in the status bar,
    // and when the controller drops it the bar goes back to Ready, unless another message replaced it.
    function drawEsphomeMessage(message) {
        if (message === shownEsphomeMessage) return;
        const previous = shownEsphomeMessage;
        shownEsphomeMessage = message;
        if (message) {
            report(message.text, message.type);
        } else if (previous && byId('status-message').textContent === previous.text) {
            report(READY, '');
        }
    }

    function setupEsphome() {
        const api = window.DlEsphome;
        if (!api) return;
        const box = document.getElementById('esphomeBox');
        const button = document.getElementById('esphomeBtn');
        const state = document.getElementById('esphomeState');
        const name = document.getElementById('esphomeName');
        const port = document.getElementById('esphomePort');
        const clients = document.getElementById('esphomeClients');
        const toggle = document.getElementById('esphomeToggle');
        const keyText = document.getElementById('esphomeKey');
        const show = document.getElementById('esphomeShow');
        const copy = document.getElementById('esphomeCopy');
        const regen = document.getElementById('esphomeRegen');

        function draw(current) {
            const status = current.status;
            box.classList.toggle('hidden', !current.open);
            button.classList.toggle('active', current.open);
            button.setAttribute('aria-expanded', current.open ? 'true' : 'false');
            if (status) {
                state.textContent = status.enabled ? (status.running ? 'On, running' : 'On, not running') : 'Off';
            } else {
                state.textContent = current.statusFailed ? 'Could not read the status' : 'Loading...';
            }
            name.textContent = status ? status.name : '-';
            port.textContent = status ? String(status.port) : '-';
            clients.textContent = status ? String(status.clients) : '-';
            toggle.textContent = status && status.enabled ? 'Turn off' : 'Turn on';
            keyText.textContent = current.key === null ? 'Hidden' : current.key;
            show.textContent = current.key === null ? 'Show' : 'Hide';
            regen.textContent = current.armed ? 'Press again to confirm' : 'Regenerate key';
            [toggle, show, copy, regen].forEach(function (control) { control.disabled = current.busy; });
            drawEsphomeMessage(current.message);
        }

        // The timers are wrapped: a browser refuses setTimeout called as a method of another object.
        const controller = api.createController({
            request: esphomeRequest,
            copyText: esphomeCopy,
            timers: {
                setTimeout: function (fn, ms) { return setTimeout(fn, ms); },
                clearTimeout: function (id) { clearTimeout(id); },
                setInterval: function (fn, ms) { return setInterval(fn, ms); },
                clearInterval: function (id) { clearInterval(id); }
            },
            onChange: draw
        });

        button.addEventListener('click', function () { controller.toggle(); });
        toggle.addEventListener('click', function () { controller.toggleEnabled(); });
        show.addEventListener('click', function () {
            if (controller.getState().key === null) controller.showKey(); else controller.hideKey();
        });
        copy.addEventListener('click', function () { controller.copyKey(); });
        regen.addEventListener('click', function () { controller.regenerate(); });
        document.addEventListener('visibilitychange', function () {
            if (document.hidden) controller.pageHidden(); else controller.pageVisible();
        });
        window.addEventListener('pagehide', function () { controller.pageHide(); });
        if (document.hidden) controller.pageHidden();
        draw(controller.getState());
    }

    document.getElementById('searchBox').addEventListener('input', function () { renderApps(filterApps()); });
    revealBtn.addEventListener('click', function () {
        showHidden = !showHidden;
        drawRevealButton();
        renderApps(filterApps());
    });
    document.getElementById('uploadBtn').addEventListener('click', uploadApk);
    document.getElementById('logoutBtn').addEventListener('click', async function () {
        try {
            await dlFetch('/api/logout', { method: 'POST' });
        } finally {
            window.location.replace('/');
        }
    });

    renderConnection();
    drawRevealButton();
    setupEsphome();
    loadApps();
})();
