'use strict';
(function () {
    const form = document.getElementById('loginForm');
    const input = document.getElementById('code');
    const msg = document.getElementById('message');

    function showError(text) {
        msg.className = 'message error';
        msg.textContent = text;
    }

    form.addEventListener('submit', async function (e) {
        e.preventDefault();
        try {
            const response = await dlFetch('/api/login', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ code: input.value.trim() })
            });
            if (response.ok) {
                window.location.replace('/');
                return;
            }
            let text = 'Login failed.';
            try {
                const result = await response.json();
                if (result && result.message) text = result.message;
            } catch (ignored) { /* keep the generic text */ }
            showError(text);
            input.value = '';
            input.focus();
        } catch (error) {
            showError('Could not reach the device.');
        }
    });
})();
