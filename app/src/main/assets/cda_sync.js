// Runs on the pages of cda.pl in the window of CdaSync, reads the folders of the user who is logged in.
// It can also read those of somebody else, see CdaShare, for which nobody has to be logged in.
// Nothing calls back to the app, it asks for the state again and again instead.
(() => {
    'use strict';
    if (window.__mpvCda) return;

    const TREE = '#navigation_foldery';
    const PAGE_SIZE = 36;
    const WORKERS = 2;
    const PAUSE = 150;
    const MAX_ERRORS = 5;

    const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
    const clean = text => (text || '').replace(/\s+/g, ' ').trim();
    const byName = new Intl.Collator('pl', { numeric: true, sensitivity: 'base' }).compare;
    const passwordField = doc => doc.querySelector('form[action$="/login"] input[name="password"]');

    /** Whether a page asks for the password of a folder */
    const isLocked = doc => !!doc.querySelector('input[name="folderinputPassword"]');

    let sent = false;
    let guest = false;
    let scan = null;

    // ---------- pages ----------

    /** @param form what to send, if anything */
    async function getDoc(url, form) {
        let error;
        for (const wait of [0, 2000, 6000]) {
            if (wait) await sleep(wait);
            try {
                const answer = await fetch(url, form ?
                    { credentials: 'same-origin', method: 'POST', body: new URLSearchParams(form) } : { credentials: 'same-origin' });
                if (answer.ok) {
                    const doc = new DOMParser().parseFromString(await answer.text(), 'text/html');
                    // the session has ended in the meantime, everything would look empty
                    if (!guest && passwordField(doc)) throw Object.assign(new Error('login'), { fatal: true });
                    return doc;
                }
                error = new Error('http ' + answer.status);
                if (answer.status === 404) break;
            } catch (e) {
                if (e.fatal) throw e;
                error = e;
            }
        }
        throw error;
    }

    function folderKey(href) {
        const match = new URL(href, location.origin).pathname.match(/\/folder(?:\/(\d+)|-glowny)/);
        return match ? match[1] || 'main' : null;
    }

    /** @param inside key of a folder if only those in it are needed */
    function readFolders(doc, inside) {
        const out = new Map();
        const within = inside ? `${TREE} li[data-foldery-id="${inside}"]` : TREE;
        for (const a of doc.querySelectorAll(`${within} a[href*="/folder"]`)) {
            const url = new URL(a.getAttribute('href'), location.origin);
            const key = folderKey(url.href);
            if (!key || key === inside || out.has(key) || url.origin !== location.origin) continue;
            const label = a.querySelector('.folder-title') || a.querySelector('.folder') || a;
            const count = clean(a.querySelector('.item-file')?.textContent).match(/^\(\s*(\d+)\s*\)$/);
            out.set(key, {
                key, url: url.href, count: count ? +count[1] : -1,
                name: clean(label.textContent).replace(/\s*\(\s*\d+\s*\)$/, '') || key,
            });
        }
        return out;
    }

    function videoId(href) {
        const url = new URL(href, location.origin);
        const match = /(^|\.)cda\.pl$/.test(url.hostname) && url.pathname.match(/^\/video\/([0-9a-z]*\d[0-9a-z]*)(?:\/vfilm)?\/?$/);
        return match && !/^p\d+$/.test(match[1]) ? match[1] : null;
    }

    function seconds(text) {
        const match = clean(text).match(/^(?:(\d+):)?(\d{1,2}):(\d{2})$/);
        return match ? (+match[1] || 0) * 3600 + +match[2] * 60 + +match[3] : -1;
    }

    /** Other links to videos on the page are advertisements. */
    function readVideos(doc) {
        const found = new Map();
        for (const row of doc.querySelectorAll('[data-file_id]')) {
            for (const a of row.querySelectorAll('a[href*="/video/"]')) {
                const id = videoId(a.getAttribute('href'));
                if (!id) continue;
                const video = found.get(id) || { id, title: '', time: -1 };
                const text = clean(a.textContent);
                if (text.length > video.title.length && seconds(text) < 0) video.title = text;
                if (!video.title) video.title = clean(a.querySelector('img')?.alt);
                if (video.time < 0) {
                    const time = row.querySelector('.time-inline, .time-thumb-fold');
                    if (time) video.time = seconds(time.textContent);
                }
                if (row.querySelector('.flag-video-premium')) video.paid = true;
                found.set(id, video);
            }
        }
        return found;
    }

    /** Where the next page of a folder could be, the most likely address first */
    function nextPages(doc, folderUrl, current, page, full) {
        const out = [];
        const add = href => {
            if (!href || /^(#|javascript:)/i.test(href.trim())) return;
            const url = new URL(href, current);
            url.hash = '';
            if (url.origin === location.origin && !out.includes(url.href)) out.push(url.href);
        };
        const links = [...doc.querySelectorAll('.paginationControl a, .pagination a, a.next, a.btn-primary')];
        const next = links.filter(a => /^następna strona/i.test(clean(a.textContent)) || a.classList.contains('next'));
        const numbered = links.filter(a => clean(a.textContent) === String(page + 1));
        for (const a of [...next, ...numbered]) add(a.getAttribute('href'));
        const expected = next.length > 0 || numbered.length > 0;
        if (expected || full) {
            const path = new URL(folderUrl).pathname.replace(/\/vfilm(\/\d+)?\/?$/, '').replace(/\/$/, '');
            add(`${path}/vfilm/${page + 1}`);
            add(`${path}/${page + 1}`);
        }
        return { urls: out, expected };
    }

    /**
     * @param password empty if there is none
     * @param keepOrder whether the videos should be in the order of the site instead of by name
     */
    async function readFolder(folder, password, keepOrder) {
        const videos = new Map();
        const collect = doc => {
            const before = videos.size;
            for (const [id, video] of readVideos(doc)) if (!videos.has(id)) videos.set(id, video);
            return videos.size - before;
        };
        let url = folder.url;
        let doc = await getDoc(url);
        // after that the site remembers it
        if (password && isLocked(doc)) doc = await getDoc(url, { folderinputPassword: password });
        const page1 = doc;
        const locked = isLocked(doc);
        let added = collect(doc);
        const visited = new Set([url]);
        let complete = !locked && (added > 0 || folder.count <= 0);
        for (let page = 1; added && page < 500; page++) {
            // no need to look for more if there are as many as there should be
            if (folder.count > 0 && videos.size >= folder.count) break;
            const { urls, expected } = nextPages(doc, folder.url, url, page, added >= PAGE_SIZE);
            added = 0;
            for (const candidate of urls) {
                if (visited.has(candidate)) continue;
                visited.add(candidate);
                await sleep(PAUSE);
                try {
                    const nextDoc = await getDoc(candidate);
                    scan.pages++;
                    added = collect(nextDoc);
                    if (added) {
                        doc = nextDoc;
                        url = candidate;
                        break;
                    }
                } catch (e) {
                    if (e.fatal) throw e;
                    // another address may work
                }
            }
            if (!added && expected) complete = false;
        }
        const list = [...videos.values()];
        if (!keepOrder) list.sort((a, b) => byName(a.title, b.title));
        return { videos: list, page: page1, locked, complete };
    }

    /**
     * @param known numbers of videos by folder. Those that still have as many aren't read,
     *     null to read everything
     * @param share null for the folders of the user, otherwise the key of the one to read, its password and keepOrder, see readFolder
     */
    async function runScan(known, share) {
        guest = !!share;
        const main = await getDoc(location.href);
        const inside = share && share.key !== 'main' ? share.key : null;
        const all = readFolders(main);
        let queue = [...all.values()];
        if (inside && queue.length) {
            const names = main.querySelectorAll('#folder-replace .folder-one-line a');
            queue = [all.get(inside) || { key: inside, url: location.href.replace(/[?#].*$/, ''), count: -1,
                name: clean(names.length ? names[names.length - 1].textContent : '') || inside },
                ...readFolders(main, inside).values()];
        }
        if (!queue.length) throw new Error('folders');
        // Something was deleted, or is inside of another folder
        if (known && Object.keys(known).some(key => !queue.some(folder => folder.key === key))) known = null;
        const seen = new Set(queue.map(folder => folder.key));
        const results = [];
        let next = 0;
        let errors = 0;
        let fatal = null;
        scan.total = queue.length;

        async function work() {
            while (next < queue.length && !fatal) {
                const index = next++;
                const folder = queue[index];
                const out = { key: folder.key, name: folder.name, count: folder.count };
                results[index] = out;
                if (known && folder.count >= 0 && known[folder.key] === folder.count) {
                    out.same = true;
                } else {
                    try {
                        const read = await readFolder(folder, share ? share.password : '', share && share.keepOrder);
                        // those that only paying users of the site can watch don't play here
                        out.videos = read.videos.filter(video => !share || !video.paid).map(video => [video.id, video.title || video.id, video.time]);
                        out.failed = !read.complete;
                        out.locked = read.locked;
                        for (const [key, inner] of readFolders(read.page, inside ? folder.key : null)) {
                            if (seen.has(key)) continue;
                            seen.add(key);
                            queue.push(inner);
                        }
                        scan.total = queue.length;
                    } catch (e) {
                        if (e.fatal || ++errors > MAX_ERRORS) fatal = e;
                        out.videos = [];
                        out.failed = true;
                    }
                    await sleep(PAUSE);
                }
                scan.done++;
            }
        }
        await Promise.all(Array.from({ length: WORKERS }, work));
        if (fatal) throw fatal;
        // the way the user's name is really written
        const root = main.querySelector(`${TREE} a[href*="/folder-glowny"]`);
        const user = root ? new URL(root.getAttribute('href'), location.origin).pathname.split('/')[1] : '';
        return { full: !known, user, folders: results };
    }

    // ---------- called by the app ----------

    window.__mpvCda = {
        state() {
            if (window._cf_chl_opt || document.querySelector('#challenge-form, #challenge-running')) return 'challenge';
            if (document.readyState === 'loading') return 'loading';
            if (passwordField(document)) return sent ? 'sent' : 'login';
            return document.querySelector(TREE) ? 'folders' : 'other';
        },
        /** For a page that doesn't need a login. @param path where it is, in lower case */
        stateAt(path) {
            const state = this.state();
            if (state === 'challenge' || state === 'loading') return state;
            if (!location.pathname.toLowerCase().startsWith(path)) return 'elsewhere';
            return document.querySelector(TREE) ? 'folders' : 'other';
        },
        login(user, password) {
            const field = passwordField(document);
            if (!field || sent) return;
            sent = true;
            field.form.querySelector('input[name="username"]').value = user;
            field.value = password;
            const button = field.form.querySelector('[type="submit"]');
            if (button) button.click(); else field.form.submit();
        },
        /** Lets the user try something else */
        reset() { sent = false; },
        scan(known, share) {
            if (scan && !scan.result) return;
            scan = { done: 0, total: 0, pages: 0, error: '', result: null };
            runScan(known, share).then(result => { scan.result = result; }, e => { scan.error = clean(e.message) || 'error'; });
        },
        progress() {
            return JSON.stringify(scan);
        },
    };
})();
