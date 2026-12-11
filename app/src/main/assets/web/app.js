'use strict';
(function () {
    // How often the open page re-reads the app list, so installs and removals show up without a reload.
    const APP_POLL_MS = 5000;

    let allApps = [];
    let lastAppsJson = '';
    let packageOps = false;
    let healthCheckInterval;
    let appPollInterval;
    let messageTimer;

    const appList = document.getElementById('appList');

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

    // Re-reads the list and redraws it only when it changed. A failed read leaves the list as it is.
    async function refreshApps() {
        try {
            const response = await dlFetch('/api/apps');
            if (!response.ok) return;
            const text = await response.text();
            if (text === lastAppsJson) return;
            allApps = JSON.parse(text);
            lastAppsJson = text;
            renderApps(filterApps());
        } catch (error) {
            // Keep showing the last list.
        }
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

    document.getElementById('searchBox').addEventListener('input', function () { renderApps(filterApps()); });
    document.getElementById('uploadBtn').addEventListener('click', uploadApk);
    document.getElementById('logoutBtn').addEventListener('click', async function () {
        try {
            await dlFetch('/api/logout', { method: 'POST' });
        } finally {
            window.location.replace('/');
        }
    });

    loadApps();
})();
