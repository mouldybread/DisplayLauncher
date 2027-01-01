(function (root, factory) {
    if (typeof module === 'object' && module.exports) {
        module.exports = factory();
    } else {
        root.DlToken = factory();
    }
}(typeof self !== 'undefined' ? self : this, function () {
    'use strict';

    // How long the second press of Replace or Remove waits.
    var ARM_MS = 3000;

    function validToken(text) {
        return typeof text === 'string' && /^[0-9a-f]{64}$/.test(text);
    }

    // The logic behind the API token box. It has no DOM: env gives it fetch, the timers, a way to
    // copy text, a report line and render(view). The device keeps only a hash of the token, so a
    // new token can be shown once, right after it is made. It is held in one variable until Hide,
    // a new action or leaving the page drops it. It is never stored or put in a message.
    function createController(env) {
        var exists = null;
        var token = null;
        var armed = null;
        var armTimer = null;
        var busy = false;

        function render() {
            env.render({ exists: exists, token: token, armed: armed, busy: busy });
        }

        function disarm() {
            if (armTimer !== null) {
                env.clearTimeout(armTimer);
                armTimer = null;
            }
            armed = null;
        }

        function arm(what, warning) {
            disarm();
            armed = what;
            armTimer = env.setTimeout(function () {
                armTimer = null;
                armed = null;
                render();
            }, ARM_MS);
            env.report(warning, 'warn');
            render();
            return Promise.resolve(false);
        }

        function request(path, options) {
            return env.fetch(path, options).then(function (response) {
                if (response.status === 401) {
                    var denied = new Error('Signed out');
                    denied.unauthorized = true;
                    throw denied;
                }
                return Promise.resolve().then(function () {
                    return response.json();
                }).catch(function () {
                    return {};
                }).then(function (body) {
                    if (!response.ok) {
                        throw new Error(body && typeof body.message === 'string' ? body.message : 'HTTP ' + response.status);
                    }
                    return body || {};
                });
            });
        }

        function fail(error) {
            if (error && error.unauthorized) {
                env.onUnauthorized();
                return false;
            }
            env.report('✗ ' + (error && error.message ? error.message : 'Request failed'), 'error');
            return false;
        }

        function refresh() {
            return request('/api/token').then(function (body) {
                exists = body.exists === true;
                render();
                return true;
            }, function (error) {
                if (error && error.unauthorized) env.onUnauthorized();
                return false;
            });
        }

        function whileBusy(task) {
            busy = true;
            render();
            return task().then(function (ok) {
                busy = false;
                render();
                return ok;
            });
        }

        // Makes the first token at once. Replacing one needs a second press within three seconds.
        function make() {
            if (busy) return Promise.resolve(false);
            if (exists && armed !== 'replace') {
                return arm('replace', '⚠️ Press again to replace the API token. Scripts that use the old one stop working');
            }
            disarm();
            token = null;
            return whileBusy(function () {
                return request('/api/token/regenerate', { method: 'POST' }).then(function (body) {
                    if (!validToken(body.token)) throw new Error('The device sent no token');
                    token = body.token;
                    exists = true;
                    env.report('✓ New API token made. Copy it now: it is shown only once', 'success');
                    return true;
                }).catch(fail);
            });
        }

        function revoke() {
            if (busy || !exists) return Promise.resolve(false);
            if (armed !== 'revoke') {
                return arm('revoke', '⚠️ Press again to remove the API token. Scripts that use it stop working');
            }
            disarm();
            token = null;
            return whileBusy(function () {
                return request('/api/token/revoke', { method: 'POST' }).then(function () {
                    exists = false;
                    env.report('✓ API token removed', 'success');
                    return true;
                }).catch(fail);
            });
        }

        function copy() {
            if (token === null) return Promise.resolve(false);
            return env.copyText(token).then(function () {
                env.report('✓ Token copied', 'success');
                return true;
            }, function () {
                env.report('✗ Copy failed. Select the token and copy it by hand', 'error');
                return false;
            });
        }

        function hide() {
            token = null;
            render();
            return Promise.resolve(true);
        }

        // For leaving the page: nothing secret stays behind.
        function clearSecrets() {
            var changed = token !== null || armed !== null;
            token = null;
            disarm();
            if (changed) render();
        }

        return {
            refresh: refresh,
            make: make,
            revoke: revoke,
            copy: copy,
            hide: hide,
            clearSecrets: clearSecrets,
            render: render
        };
    }

    // The page: finds the elements, draws a view and passes the clicks to the controller.
    function wire(win) {
        var doc = win.document;

        function byId(id) {
            return doc.getElementById(id);
        }

        function report(message, kind) {
            var node = byId('status-message');
            node.textContent = message;
            node.className = 'message' + (kind ? ' ' + kind : '');
        }

        function copyText(text) {
            if (win.navigator.clipboard && win.navigator.clipboard.writeText) {
                return win.navigator.clipboard.writeText(text);
            }
            return Promise.reject(new Error('No clipboard'));
        }

        function render(view) {
            byId('tokenState').textContent = view.exists === null ? 'Checking…' : (view.exists ? 'Set' : 'None');
            var input = byId('tokenValue');
            input.value = view.token === null ? '' : view.token;
            input.classList.toggle('hidden', view.token === null);
            byId('tokenHint').classList.toggle('hidden', view.token === null);

            var make = byId('tokenMake');
            make.textContent = view.armed === 'replace' ? 'Press again to confirm' : (view.exists ? 'Replace token' : 'Generate token');
            make.classList.toggle('armed', view.armed === 'replace');
            make.disabled = view.busy || view.exists === null;

            byId('tokenCopy').classList.toggle('hidden', view.token === null);
            byId('tokenHide').classList.toggle('hidden', view.token === null);

            var revoke = byId('tokenRevoke');
            revoke.textContent = view.armed === 'revoke' ? 'Press again to confirm' : 'Remove token';
            revoke.classList.toggle('armed', view.armed === 'revoke');
            revoke.disabled = view.busy || view.exists !== true;
        }

        var controller = createController({
            fetch: function (path, options) { return win.fetch(path, options); },
            render: render,
            report: report,
            copyText: copyText,
            setTimeout: function (fn, ms) { return win.setTimeout(fn, ms); },
            clearTimeout: function (id) { win.clearTimeout(id); },
            onUnauthorized: function () { win.location.replace('/'); }
        });

        byId('tokenMake').addEventListener('click', function () { controller.make(); });
        byId('tokenCopy').addEventListener('click', function () { controller.copy(); });
        byId('tokenHide').addEventListener('click', function () { controller.hide(); });
        byId('tokenRevoke').addEventListener('click', function () { controller.revoke(); });
        win.addEventListener('pagehide', function () { controller.clearSecrets(); });

        controller.render();
        controller.refresh();
    }

    if (typeof document !== 'undefined' && typeof window !== 'undefined' && document.getElementById('tokenBox')) {
        wire(window);
    }

    return {
        ARM_MS: ARM_MS,
        validToken: validToken,
        createController: createController
    };
}));
