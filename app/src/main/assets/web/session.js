'use strict';
// Shared by every page. API calls go through dlFetch; a 401 means the session has ended,
// so the page reloads and the server shows the login page.
async function dlFetch(url, options) {
    const response = await fetch(url, Object.assign({ credentials: 'same-origin' }, options || {}));
    if (response.status === 401 && url !== '/api/login') {
        window.location.replace('/');
        throw new Error('Not logged in');
    }
    return response;
}
