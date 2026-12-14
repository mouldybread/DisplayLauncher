'use strict';
// The logic of the ESPHome box on the control panel (CP8 of #38). It has no DOM and no fetch of its
// own: the page passes in `request`, `copyText` and the timers, so Node can load this file and test
// it (scripts/ci/web-esphome-test.js). The code that draws the box is in app.js.
//
// The key is the one secret here. It is held only while it is shown, for at most KEY_SHOW_MS, and
// is cleared on Hide, when the box closes, when the tab is hidden, on pagehide and when a new key
// arrives. It is never written to storage, never put in a message, and never read from the status
// answer: the status is copied field by field, so a stray field in it is dropped.
(function (root) {
    var POLL_MS = 5000;
    var KEY_SHOW_MS = 60000;
    var CONFIRM_MS = 3000;
    var MESSAGE_MS = 4000;

    // The key is 32 bytes as standard base64: 43 characters and one padding sign.
    function validKey(text) {
        return typeof text === 'string' && /^[A-Za-z0-9+\/]{43}=$/.test(text);
    }

    // Copies the known fields of a status answer and nothing else.
    function pickStatus(body) {
        return {
            enabled: body.enabled === true,
            running: body.running === true,
            name: typeof body.name === 'string' ? body.name : '',
            port: Number(body.port) || 0,
            clients: Number(body.clients) || 0
        };
    }

    // The server's own message for a refused request, or the fallback. Messages never hold a key.
    function failureText(result, fallback) {
        var text = result && result.body && result.body.message;
        return typeof text === 'string' && text.length > 0 && text.length <= 200 ? text : fallback;
    }

    // deps.request(method, url, payload) -> Promise of { ok, status, body } (body is parsed JSON or null)
    // deps.copyText(text) -> Promise of true when the text was copied
    // deps.timers -> { setTimeout, clearTimeout, setInterval, clearInterval }
    // deps.onChange(state) is called after every change, to draw the box.
    function createController(deps) {
        var request = deps.request;
        var copyText = deps.copyText;
        var timers = deps.timers;
        var onChange = deps.onChange || function () {};

        var isOpen = false;
        var visible = true;
        var status = null;
        var statusFailed = false;
        var key = null;
        var keyEpoch = 0;
        var armed = false;
        var busy = false;
        var message = null;
        var pollTimer = null;
        var keyTimer = null;
        var armTimer = null;
        var messageTimer = null;

        function getState() {
            return {
                open: isOpen,
                status: status === null ? null : pickStatus(status),
                statusFailed: statusFailed,
                key: key,
                armed: armed,
                busy: busy,
                message: message
            };
        }

        function emit() {
            onChange(getState());
        }

        function say(type, text) {
            message = { type: type, text: text };
            if (messageTimer !== null) timers.clearTimeout(messageTimer);
            messageTimer = timers.setTimeout(function () {
                messageTimer = null;
                message = null;
                emit();
            }, MESSAGE_MS);
        }

        function clearKey() {
            keyEpoch += 1;
            key = null;
            if (keyTimer !== null) {
                timers.clearTimeout(keyTimer);
                keyTimer = null;
            }
            emit();
        }

        function setKey(text) {
            key = text;
            if (keyTimer !== null) timers.clearTimeout(keyTimer);
            keyTimer = timers.setTimeout(function () {
                keyTimer = null;
                clearKey();
            }, KEY_SHOW_MS);
            emit();
        }

        function disarm() {
            var was = armed;
            armed = false;
            if (armTimer !== null) {
                timers.clearTimeout(armTimer);
                armTimer = null;
            }
            if (was) emit();
        }

        async function refreshStatus() {
            try {
                var result = await request('GET', '/api/esphome/status');
                if (result.ok && result.body) {
                    status = pickStatus(result.body);
                    statusFailed = false;
                } else {
                    statusFailed = true;
                }
            } catch (error) {
                statusFailed = true;
            }
            emit();
        }

        function startPolling() {
            if (pollTimer !== null) return;
            pollTimer = timers.setInterval(function () {
                if (isOpen && visible) refreshStatus();
            }, POLL_MS);
        }

        function stopPolling() {
            if (pollTimer === null) return;
            timers.clearInterval(pollTimer);
            pollTimer = null;
        }

        // One action at a time. A request that fails to arrive is a message, never an exception.
        async function run(action) {
            if (busy) return;
            busy = true;
            emit();
            try {
                await action();
            } catch (error) {
                say('error', 'Could not reach the device.');
            }
            busy = false;
            emit();
        }

        async function readKey() {
            var result = await request('GET', '/api/esphome/key');
            if (!result.ok || !result.body || !validKey(result.body.key)) return null;
            return result.body.key;
        }

        return {
            getState: getState,

            open: function () {
                if (isOpen) return;
                isOpen = true;
                emit();
                if (visible) {
                    refreshStatus();
                    startPolling();
                }
            },

            close: function () {
                if (!isOpen) return;
                isOpen = false;
                stopPolling();
                disarm();
                clearKey();
            },

            toggle: function () {
                if (isOpen) this.close(); else this.open();
            },

            // The page is hidden: no key stays in memory and nothing is polled.
            pageHidden: function () {
                visible = false;
                stopPolling();
                clearKey();
            },

            pageVisible: function () {
                visible = true;
                if (isOpen) {
                    refreshStatus();
                    startPolling();
                }
            },

            pageHide: function () {
                stopPolling();
                clearKey();
            },

            setEnabled: function (enabled) {
                return run(async function () {
                    var result = await request('POST', '/api/esphome/settings', { enabled: enabled === true });
                    if (!result.ok || !result.body) {
                        say('error', failureText(result, 'Could not change the setting.'));
                        return;
                    }
                    status = pickStatus(result.body);
                    statusFailed = false;
                    say('success', enabled === true ? 'ESPHome turned on.' : 'ESPHome turned off.');
                });
            },

            toggleEnabled: function () {
                return this.setEnabled(!(status !== null && status.enabled));
            },

            showKey: function () {
                return run(async function () {
                    var epoch = keyEpoch;
                    var text = await readKey();
                    // Hidden, closed or replaced while the request was out: the key is not shown.
                    if (epoch !== keyEpoch) return;
                    if (text === null) {
                        say('error', 'Could not read the key.');
                        return;
                    }
                    setKey(text);
                });
            },

            hideKey: function () {
                clearKey();
            },

            // Copies without showing the key, and does not keep it.
            copyKey: function () {
                return run(async function () {
                    var text = await readKey();
                    if (text === null) {
                        say('error', 'Could not read the key.');
                        return;
                    }
                    var copied = false;
                    try {
                        copied = (await copyText(text)) === true;
                    } catch (error) {
                        copied = false;
                    }
                    text = null;
                    say(copied ? 'success' : 'error',
                        copied ? 'Key copied.' : 'Could not copy. Use Show and copy it by hand.');
                });
            },

            // The first press arms the button; a second press within CONFIRM_MS makes the new key.
            regenerate: function () {
                if (busy) return Promise.resolve();
                if (!armed) {
                    armed = true;
                    armTimer = timers.setTimeout(function () {
                        armTimer = null;
                        armed = false;
                        emit();
                    }, CONFIRM_MS);
                    emit();
                    return Promise.resolve();
                }
                disarm();
                return run(async function () {
                    var result = await request('POST', '/api/esphome/regenerate-key');
                    if (!result.ok || !result.body || !validKey(result.body.key)) {
                        say('error', failureText(result, 'Could not make a new key.'));
                        return;
                    }
                    clearKey();
                    setKey(result.body.key);
                    var count = Number(result.body.disconnected) || 0;
                    say('success', 'New key saved. ' + count + (count === 1 ? ' client was' : ' clients were') + ' disconnected.');
                    await refreshStatus();
                });
            }
        };
    }

    var api = {
        createController: createController,
        POLL_MS: POLL_MS,
        KEY_SHOW_MS: KEY_SHOW_MS,
        CONFIRM_MS: CONFIRM_MS,
        validKey: validKey
    };
    if (typeof module !== 'undefined' && module.exports) {
        module.exports = api;
    } else {
        root.DlEsphome = api;
    }
})(typeof window !== 'undefined' ? window : globalThis);
