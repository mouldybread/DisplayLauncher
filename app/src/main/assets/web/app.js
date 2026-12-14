'use strict';
(function () {
    // How often the open page re-reads the app list and the Remote install setting, so installs,
    // removals and a change made on the device show up without a reload.
    const APP_POLL_MS = 5000;

    let allApps = [];
    let lastAppsJson = '';
    let packageOps = false;
    let remoteBusy = false;
    let healthCheckInterval;
    let appPollInterval;
    let messageTimer;

    const appList = document.getElementById('appList');
    const remoteBtn = document.getElementById('remoteInstallBtn');
    const uploadSection = document.getElementById('uploadSection');

    function showMessage(type, text) {
        const msg = document.getElementById('message');
        msg.className = 'message ' + type;
        msg.textContent = text;
        clearTimeout(messageTimer);
        messageTimer = setTimeout(function () { msg.className = 'message'; }, 3000);
    }

    function setListText(text, className) {
        appList.className = 'loading';
        appList.replaceChildren();
        const p = document.createElement('p');
        p.className = className;
        p.textContent = text;
        appList.appendChild(p);
    }

    async function postJson(url, payload) {
        const response = await dlFetch(url, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });
        return response.json();
    }

    // The Remote install button is darker while the setting is on, and the Install APK section is there only
    // while it is on.
    function drawRemoteInstall() {
        remoteBtn.classList.toggle('active', packageOps);
        if (remoteBtn.setAttribute) remoteBtn.setAttribute('aria-pressed', packageOps ? 'true' : 'false');
        remoteBtn.disabled = remoteBusy;
        uploadSection.classList.toggle('hidden', !packageOps);
    }

    // The setting, or null when it could not be read (so a failed read changes nothing).
    async function readPackageOps() {
        try {
            const response = await dlFetch('/api/settings');
            if (!response.ok) return null;
            const settings = await response.json();
            return settings.remotePackageOps === true;
        } catch (error) {
            return null;
        }
    }

    async function loadSettings() {
        packageOps = (await readPackageOps()) === true;
        drawRemoteInstall();
    }

    async function loadApps() {
        try {
            await loadSettings();
            const response = await dlFetch('/api/apps');
            const text = await response.text();
            allApps = JSON.parse(text);
            lastAppsJson = text;
            renderApps(filterApps());
            startHealthCheck();
            startAppPolling();
        } catch (error) {
            setListText('Error loading apps. Server may be down.', 'error-text');
            setTimeout(loadApps, 5000);
        }
    }

    // Re-reads the setting and the list, and redraws only when one of them changed. A failed read
    // leaves things as they are.
    async function refreshApps() {
        let redraw = false;
        const ops = await readPackageOps();
        if (ops !== null && ops !== packageOps) {
            packageOps = ops;
            drawRemoteInstall();
            redraw = true;
        }
        try {
            const response = await dlFetch('/api/apps');
            if (response.ok) {
                const text = await response.text();
                if (text !== lastAppsJson) {
                    allApps = JSON.parse(text);
                    lastAppsJson = text;
                    redraw = true;
                }
            }
        } catch (error) {
            // Keep showing the last list.
        }
        if (redraw) renderApps(filterApps());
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

    function startHealthCheck() {
        if (healthCheckInterval) clearInterval(healthCheckInterval);
        healthCheckInterval = setInterval(async function () {
            try {
                const response = await fetch('/api/health');
                if (!response.ok) throw new Error('Health check failed');
            } catch (error) {
                console.error('Server health check failed');
            }
        }, 30000);
    }

    function makeButton(className, label, onClick) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = className;
        button.textContent = label;
        button.addEventListener('click', onClick);
        return button;
    }

    function renderApps(apps) {
        if (apps.length === 0) {
            setListText('No apps found', 'empty');
            return;
        }
        appList.className = 'app-list';
        appList.replaceChildren();
        apps.forEach(function (app) {
            const item = document.createElement('div');
            item.className = 'app-item';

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
                actions.appendChild(makeButton('uninstall-btn', 'Uninstall', function () { uninstallApp(app); }));
            }

            item.append(info, actions);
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
        if (!confirm('Uninstall ' + app.name + '?')) return;
        try {
            const result = await postJson('/api/uninstall', { packageName: app.packageName });
            showMessage(result.success ? 'success' : 'error', result.message);
            // The dialog is only open on the device. The polling above picks the change up once it is confirmed.
            if (result.success) setTimeout(refreshApps, 2000);
        } catch (error) {
            showMessage('error', 'Failed to uninstall app. Server may be down.');
        }
    }

    // Turns Remote install on or off on the device. Turning it on asks first: it lets anyone with
    // the access code upload and uninstall apps (a dialog on the device still has to be confirmed).
    async function toggleRemoteInstall() {
        if (remoteBusy) return;
        const turnOn = !packageOps;
        if (turnOn && !confirm('Turn on Remote install? Anyone with the access code will be able to upload APKs ' +
            'and uninstall apps on this device. A dialog on the device still has to be confirmed there.')) {
            return;
        }
        remoteBusy = true;
        drawRemoteInstall();
        try {
            const result = await postJson('/api/remote-install', { enabled: turnOn });
            if (result.success === true && typeof result.remotePackageOps === 'boolean') {
                packageOps = result.remotePackageOps;
                showMessage('success', result.message);
                renderApps(filterApps());
            } else {
                showMessage('error', result.message || 'Could not change Remote install.');
            }
        } catch (error) {
            showMessage('error', 'Could not reach the device.');
        } finally {
            remoteBusy = false;
            drawRemoteInstall();
        }
    }

    async function uploadApk() {
        const fileInput = document.getElementById('apkFile');
        if (!fileInput.files.length) {
            showMessage('error', 'Please select an APK file');
            return;
        }
        showMessage('success', 'Uploading APK...');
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

    function filterApps() {
        const query = document.getElementById('searchBox').value.toLowerCase();
        return allApps.filter(function (app) {
            return app.name.toLowerCase().includes(query) || app.packageName.toLowerCase().includes(query);
        });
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
        const message = document.getElementById('esphomeMessage');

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
            message.className = current.message ? 'message ' + current.message.type : 'message';
            message.textContent = current.message ? current.message.text : '';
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
    document.getElementById('uploadBtn').addEventListener('click', uploadApk);
    remoteBtn.addEventListener('click', toggleRemoteInstall);
    document.getElementById('logoutBtn').addEventListener('click', async function () {
        try {
            await dlFetch('/api/logout', { method: 'POST' });
        } finally {
            window.location.replace('/');
        }
    });

    setupEsphome();
    loadApps();
})();
