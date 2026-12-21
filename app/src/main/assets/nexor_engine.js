(function () {
    "use strict";
    if (window.__nexorEngineStarted) return;
    window.__nexorEngineStarted = true;

    const IDENTIFY_URL = "https://m.facebook.com/login/identify";

    function randBetween(min, max) {
        return Math.floor(min + Math.random() * (max - min + 1));
    }

    function reactClick(el) {
        if (!el) return;
        try { el.scrollIntoView({ block: "center", behavior: "smooth" }); } catch (e) {}
        let target = el, cx = 0, cy = 0;
        try {
            const r = el.getBoundingClientRect();
            if (r.width > 0 && r.height > 0) {
                cx = Math.round(r.left + r.width * (0.3 + Math.random() * 0.4));
                cy = Math.round(r.top + r.height * (0.3 + Math.random() * 0.4));
                const hit = document.elementFromPoint(cx, cy);
                if (hit && (el.contains(hit) || hit.contains(el))) target = hit;
            }
        } catch (e) {}
        try { el.focus(); } catch (e) {}
        const pts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy };
        for (const ev of [
            () => new PointerEvent("pointerdown", { ...pts, pointerType: "touch" }),
            () => new MouseEvent("mousedown", pts),
        ]) { try { target.dispatchEvent(ev()); } catch (e) {} }
        setTimeout(() => {
            for (const ev of [
                () => new PointerEvent("pointerup", { ...pts, pointerType: "touch" }),
                () => new MouseEvent("mouseup", pts),
            ]) { try { target.dispatchEvent(ev()); } catch (e) {} }
            try {
                if (typeof el.click === "function") el.click();
                else if (typeof target.click === "function") target.click();
                else target.dispatchEvent(new MouseEvent("click", pts));
            } catch (e) {}
            if (el.tagName !== "INPUT" && el.tagName !== "BUTTON" && el.tagName !== "A") {
                for (const t of ["keydown", "keyup"]) {
                    try { el.dispatchEvent(new KeyboardEvent(t, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, cancelable: true })); } catch (e) {}
                }
            }
        }, randBetween(55, 125));
    }

    function findIdentifyInput() {
        return [...document.querySelectorAll('input[type="text"], input[type="tel"], input[type="email"], input[type="number"], input[type="search"], input:not([type]), [role="textbox"]')].find((el) => {
            if ((el.type || "").toLowerCase() === "password") return false;
            const st = window.getComputedStyle(el);
            if (st.display === "none" || st.visibility === "hidden") return false;
            const r = el.getBoundingClientRect();
            return r.width > 80 && r.height > 20;
        }) || null;
    }

    function setNativeInputValue(input, value) {
        try { input.focus(); } catch (e) {}
        if (input.tagName === "INPUT" || input.tagName === "TEXTAREA") {
            const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, "value")?.set;
            if (setter) setter.call(input, value);
            else input.value = value;
        } else {
            input.textContent = value;
        }
        try {
            input.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: value }));
        } catch (e) {
            input.dispatchEvent(new Event("input", { bubbles: true }));
        }
        input.dispatchEvent(new Event("change", { bubbles: true }));
    }

    function typeHumanInputValue(input, value, onDone) {
        const str = String(value || "");
        let idx = 0;
        setNativeInputValue(input, "");
        const step = () => {
            const st = JSON.parse(NexorNative.getStateJson());
            if (!st.running || st.paused) return;
            idx += 1;
            setNativeInputValue(input, str.slice(0, idx));
            if (idx < str.length) setTimeout(step, randBetween(45, 90));
            else if (typeof onDone === "function") setTimeout(onDone, randBetween(1000, 1400));
        };
        setTimeout(step, randBetween(250, 450));
    }

    function pressEnter(el) {
        if (!el) return;
        try { el.focus(); } catch (e) {}
        for (const t of ["keydown", "keypress", "keyup"]) {
            try { el.dispatchEvent(new KeyboardEvent(t, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, cancelable: true })); } catch (e) {}
        }
    }

    function clickButtonByWords(words) {
        const isVisible = (el) => {
            if (!el) return false;
            const st = window.getComputedStyle(el);
            if (st.display === "none" || st.visibility === "hidden") return false;
            const r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
        };
        const getLabel = (el) => (el.innerText || el.textContent || el.value || el.getAttribute("aria-label") || "").replace(/\s+/g, " ").trim().toLowerCase();
        const btnEls = [...document.querySelectorAll('button, input[type="submit"], [role="button"], [tabindex="0"], [tabindex], a')];
        for (const passExact of [true, false]) {
            for (const w of words) {
                for (const el of btnEls) {
                    if (!isVisible(el) || el.disabled || el.getAttribute("aria-disabled") === "true") continue;
                    const txt = getLabel(el);
                    if (!txt || txt.length > 60 || txt.includes("instead")) continue;
                    if (passExact ? txt === w : txt.includes(w)) {
                        reactClick(el);
                        return true;
                    }
                }
            }
        }
        for (const w of words) {
            for (const el of document.querySelectorAll("div, span, p, a, button")) {
                if (!isVisible(el)) continue;
                const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
                if (txt === w) {
                    const clickable = el.closest('[role="button"], [tabindex], a, button') || el;
                    reactClick(clickable);
                    return true;
                }
            }
        }
        return false;
    }

    function detectTimerSeconds(textLower) {
        const hasCtx = ["wait", "try again", "request a new code", "resend", "seconds", "minute"].some((k) => textLower.includes(k));
        if (!hasCtx) return null;
        const mClock = textLower.match(/\b(\d{1,2}):([0-5]\d)\b/);
        if (mClock) { const s = parseInt(mClock[1], 10) * 60 + parseInt(mClock[2], 10); if (s >= 1 && s <= 900) return s; }
        const mSec = textLower.match(/(?:wait|in|after)\s+(\d{1,3})\s*(?:seconds?|secs?|s\b)/);
        if (mSec) { const s = parseInt(mSec[1], 10); if (s >= 1 && s <= 900) return s; }
        const mMin = textLower.match(/(?:wait|in|after)\s+(\d{1,2})\s*(?:minutes?|mins?)/);
        if (mMin) { const s = parseInt(mMin[1], 10) * 60; if (s >= 1 && s <= 900) return s; }
        if (textLower.includes("a few minutes")) return 120;
        if (textLower.includes("a minute") || textLower.includes("one minute")) return 65;
        return null;
    }

    function isWhatsAppSelected() {
        for (const r of document.querySelectorAll('input[type="radio"]:checked, [role="radio"][aria-checked="true"]')) {
            if ((r.value || "").toLowerCase().includes("whatsapp")) return true;
            let cur = r.parentElement;
            for (let i = 0; i < 5 && cur; i++) {
                const t = (cur.innerText || "").toLowerCase();
                if (t.includes("whatsapp") && !/\bsms\b/i.test(t)) return true;
                cur = cur.parentElement;
            }
        }
        return false;
    }

    function scoreSmsOptionText(optionText, targetNumber) {
        const targetDigits = (targetNumber || "").replace(/\D/g, "");
        if (!targetDigits) return 0;
        const clean = (optionText || "").replace(/\(\d{1,2}:[0-5]\d\)/g, "");
        const groups = clean.match(/\d+/g) || [];
        let best = 0;
        for (const g of groups) {
            if (g.length >= 2 && targetDigits.endsWith(g)) best = Math.max(best, g.length * 100);
        }
        return best;
    }

    function findSmsRowAndRadio(targetNumber) {
        const hasSmsWord = (s) => /\bsms\b/i.test(s);
        const smsMarkers = ["get code via sms", "send code via sms", "via sms", "text message", "carrier charges may apply"];
        const candidates = [];
        for (const r of document.querySelectorAll('input[type="radio"], [role="radio"]')) {
            const val = (r.value || r.getAttribute("value") || "").toLowerCase();
            if (val.includes("whatsapp") || val.includes("email") || val === "password") continue;
            let row = r.closest("label");
            let txt = row ? (row.innerText || "").trim() : "";
            if (!txt) {
                let cur = r.parentElement;
                for (let i = 0; i < 6 && cur; i++) {
                    const ct = (cur.innerText || "").trim();
                    const ctl = ct.toLowerCase();
                    if (ctl.includes("whatsapp") && (hasSmsWord(ctl) || ctl.includes("password"))) break;
                    if (ct && ct.length <= 220) { row = cur; txt = ct; if (hasSmsWord(ctl) || smsMarkers.some((m) => ctl.includes(m))) break; }
                    cur = cur.parentElement;
                }
            }
            const tl = txt.toLowerCase();
            if (tl.includes("whatsapp") || tl.includes("password") || tl.includes("via email")) continue;
            if (val.includes("sms") || hasSmsWord(tl) || smsMarkers.some((m) => tl.includes(m))) {
                candidates.push({ radio: r, row: row || r, text: tl, score: scoreSmsOptionText(tl, targetNumber) });
            }
        }
        if (!candidates.length) return null;
        candidates.sort((a, b) => b.score - a.score);
        if (candidates[0].score === 0 && candidates.length > 1) return { mismatch: true, count: candidates.length };
        return candidates[0];
    }

    function saveStep(st, step, waitUntil, lastActionAt, didResend, didSeeMore, resendReadyAt) {
        NexorNative.updateState(step, waitUntil, lastActionAt, !!didResend, !!didSeeMore, resendReadyAt || 0);
    }

    function tick() {
        if (typeof NexorNative === "undefined") return;
        const st = JSON.parse(NexorNative.getStateJson());
        if (!st.running || st.paused || st.step === "IDLE" || st.step === "DONE" || st.step === "NEXT_NUMBER") return;
        if (Date.now() < (st.waitUntil || 0)) return;

        const currentNumber = st.currentNumber;
        if (!currentNumber) return;

        const urlLower = location.href.toLowerCase();
        const bodyLower = (document.body?.innerText || "").trim().toLowerCase();

        if (urlLower.includes("cookie/consent") || bodyLower.includes("allow all cookies")) {
            if (clickButtonByWords(["allow all cookies", "accept all cookies", "accept all"])) {
                saveStep(st, st.step, Date.now() + 2000, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
        }

        if (bodyLower.includes("sorry, something went wrong") || (bodyLower.includes("something went wrong") && bodyLower.includes("please try again"))) {
            clickButtonByWords(["ok"]);
            NexorNative.recordAndNext("ERROR", "Sorry, something went wrong", 1300);
            return;
        }
        if (bodyLower.includes("before we send the code") || bodyLower.includes("enter these letters and numbers")) {
            NexorNative.recordAndNext("CAPTCHA", "CAPTCHA shown — skipped", 1300);
            return;
        }
        if (bodyLower.includes("sms will be available again tomorrow") || bodyLower.includes("available again tomorrow")) {
            NexorNative.recordAndNext("SKIPPED", "SMS will be available again tomorrow", 1300);
            return;
        }
        if (["we can't send sms", "we cannot send sms", "can't send sms", "cannot send sms", "cannot sms"].some((m) => bodyLower.includes(m))) {
            NexorNative.recordAndNext("SKIPPED", "SMS unavailable at this time", 1300);
            return;
        }
        if (bodyLower.includes("choose your account") || bodyLower.includes("these meta accounts match")) {
            const isAccRow = (el) => {
                const r = el.getBoundingClientRect();
                if (r.width < 150 || r.height < 40 || r.height > 180 || r.top < 50) return false;
                const t = (el.innerText || "").replace(/\s+/g, " ").trim().toLowerCase();
                if (!t || t.length < 2 || t.length > 120) return false;
                if (t.includes("choose your account") || t.includes("these meta accounts")) return false;
                if (["back", "continue", "next", "cancel", "try another way"].includes(t)) return false;
                return t.includes("facebook") || !!el.querySelector("img, svg, [role='img'], i");
            };
            const targetRow = [...document.querySelectorAll('[role="button"], [tabindex="0"], a, button, div')].find(isAccRow);
            if (targetRow) {
                reactClick(targetRow);
                setTimeout(() => pressEnter(targetRow), randBetween(140, 240));
                saveStep(st, "WAIT_IDENTIFY", Date.now() + randBetween(1200, 1800), Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
        }
        if (bodyLower.includes("enter your password") || bodyLower.includes("log in to use your profile") || (bodyLower.includes("try another way") && !bodyLower.includes("choose a way"))) {
            if (clickButtonByWords(["try another way", "choose another way", "forgot password"])) {
                saveStep(st, "WAIT_IDENTIFY", Date.now() + randBetween(1150, 1750), Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
        }

        if (st.step === "ENTER_NUMBER") {
            if (!urlLower.includes("/login/identify") && !urlLower.includes("/recover/")) {
                location.href = IDENTIFY_URL;
                saveStep(st, "ENTER_NUMBER", Date.now() + 2000, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            const onIdentify = !bodyLower.includes("choose a way") && !bodyLower.includes("confirm your account") && !bodyLower.includes("didn't receive a code") && !bodyLower.includes("we sent a code");
            const inp = onIdentify ? findIdentifyInput() : null;
            if (inp) {
                const estMs = currentNumber.length * 75 + 1700;
                typeHumanInputValue(inp, currentNumber, () => {
                    if (!clickButtonByWords(["continue", "search", "next", "submit", "cerca"])) pressEnter(inp);
                });
                saveStep(st, "WAIT_IDENTIFY", Date.now() + estMs + randBetween(1000, 1400), Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            if (Date.now() - st.lastActionAt > 30000) NexorNative.recordAndNext("ERROR", "Identify input not found", 1300);
            return;
        }

        if (st.step === "WAIT_IDENTIFY") {
            if (["temporarily blocked", "security check", "captcha", "checkpoint"].some((m) => bodyLower.includes(m) || urlLower.includes("checkpoint"))) {
                NexorNative.recordAndNext("BLOCKED", "Security check / Rate limit", 1300);
                return;
            }
            if (["no account found", "no search results", "your search did not return any results", "couldn't find your account", "could not find your account"].some((m) => bodyLower.includes(m))) {
                NexorNative.recordAndNext("NOT FOUND", "No Facebook account", 1300);
                return;
            }
            const smsOpt = findSmsRowAndRadio(currentNumber);
            if (smsOpt && smsOpt.mismatch) {
                NexorNative.recordAndNext("SKIPPED", `Last digits not matched (${smsOpt.count})`, 1300);
                return;
            }
            if (smsOpt) {
                const smsTimer = (smsOpt.text || "").match(/\((\d{1,2}):([0-5]\d)\)/);
                if (smsTimer && parseInt(smsTimer[1], 10) * 60 + parseInt(smsTimer[2], 10) > 0) {
                    saveStep(st, "WAIT_IDENTIFY", Date.now() + 1000, Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                    return;
                }
                if ((smsOpt.radio && (smsOpt.radio.disabled || smsOpt.radio.getAttribute("aria-disabled") === "true")) || (smsOpt.row && smsOpt.row.getAttribute("aria-disabled") === "true")) {
                    NexorNative.recordAndNext("SKIPPED", "SMS option disabled", 1300);
                    return;
                }
                reactClick(smsOpt.row);
                saveStep(st, "CLICK_SMS_CONTINUE", Date.now() + randBetween(1100, 1650), Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            if (!st.didSeeMore && (bodyLower.includes("see more") || bodyLower.includes("show more"))) {
                if (clickButtonByWords(["see more", "see more options", "show more"])) {
                    saveStep(st, "WAIT_IDENTIFY", Date.now() + randBetween(1100, 1650), Date.now(), st.didResend, true, st.resendReadyAt);
                    return;
                }
            }
            const identifyTimer = detectTimerSeconds(bodyLower);
            if (identifyTimer > 0 && !urlLower.includes("recover/code")) {
                saveStep(st, "WAIT_IDENTIFY", Date.now() + 1000, Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            if ((bodyLower.includes("choose a way to log in") || bodyLower.includes("choose a way to confirm")) && !bodyLower.includes("try another way") && (st.didSeeMore || !bodyLower.includes("see more")) && Date.now() - st.lastActionAt > 1500) {
                NexorNative.recordAndNext("SKIPPED", "No SMS option on screen", 1300);
                return;
            }
            if (Date.now() - st.lastActionAt > 30000) NexorNative.recordAndNext("SKIPPED", "No SMS option available", 1300);
            return;
        }

        if (st.step === "CLICK_SMS_CONTINUE") {
            const smsCheck = findSmsRowAndRadio(currentNumber);
            if (smsCheck && !smsCheck.mismatch) {
                const uncheckedInput = smsCheck.radio && smsCheck.radio.tagName === "INPUT" && !smsCheck.radio.checked;
                const uncheckedAria = smsCheck.radio && smsCheck.radio.getAttribute("aria-checked") === "false";
                if (isWhatsAppSelected() || uncheckedInput || uncheckedAria) {
                    reactClick(smsCheck.row);
                    if (smsCheck.radio && smsCheck.radio !== smsCheck.row) reactClick(smsCheck.radio);
                    saveStep(st, "CLICK_SMS_CONTINUE", Date.now() + randBetween(1050, 1550), st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                    return;
                }
            }
            if (isWhatsAppSelected()) {
                if (Date.now() - st.lastActionAt > 30000) NexorNative.recordAndNext("TIMEOUT", "SMS selection timed out", 1300);
                else saveStep(st, "CLICK_SMS_CONTINUE", Date.now() + 600, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            clickButtonByWords(["continue", "send", "next", "submit", "get code"]);
            saveStep(st, "WAIT_OTP_CONFIRM", Date.now() + randBetween(1200, 1800), Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
            return;
        }

        if (st.step === "WAIT_OTP_CONFIRM") {
            if (bodyLower.includes("choose a way") && Date.now() - st.lastActionAt > 2200 && Date.now() - st.lastActionAt < 10000) {
                if (isWhatsAppSelected()) saveStep(st, "CLICK_SMS_CONTINUE", Date.now() + 500, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                else { clickButtonByWords(["continue", "send", "next", "submit"]); saveStep(st, "WAIT_OTP_CONFIRM", Date.now() + 1200, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt); }
                return;
            }
            const waitSecs = detectTimerSeconds(bodyLower);
            if (waitSecs && !urlLower.includes("recover/code")) {
                saveStep(st, "WAIT_OTP_CONFIRM", Date.now() + 1000, Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                return;
            }
            const otpSent = urlLower.includes("recover/code") || ["enter security code", "enter the code", "enter code", "we sent your code", "we sent a code via sms", "didn't receive a code", "6-digit code", "8-digit code"].some((m) => bodyLower.includes(m));
            if (otpSent) {
                if ((bodyLower.includes("whatsapp") || bodyLower.includes("email")) && !bodyLower.includes("sms")) {
                    if (clickButtonByWords(["send code via sms", "try another way", "choose another way"])) {
                        saveStep(st, "WAIT_IDENTIFY", Date.now() + 2000, Date.now(), st.didResend, st.didSeeMore, st.resendReadyAt);
                        return;
                    }
                    NexorNative.recordAndNext("SKIPPED", "Switched to WhatsApp", 1300);
                    return;
                }
                if (!st.didResend && (bodyLower.includes("didn't receive a code") || bodyLower.includes("didn't get a code"))) {
                    if (!st.resendReadyAt) {
                        saveStep(st, "WAIT_OTP_CONFIRM", Date.now() + 5000, st.lastActionAt, st.didResend, st.didSeeMore, Date.now() + 5000);
                        return;
                    }
                    if (Date.now() < st.resendReadyAt) {
                        saveStep(st, "WAIT_OTP_CONFIRM", st.resendReadyAt, st.lastActionAt, st.didResend, st.didSeeMore, st.resendReadyAt);
                        return;
                    }
                    if (clickButtonByWords(["didn't receive a code?", "didn't receive a code", "didn't get a code?", "didn't get a code"])) {
                        saveStep(st, "WAIT_IDENTIFY", Date.now() + 1200, Date.now(), true, st.didSeeMore, 0);
                        return;
                    }
                }
                const wasResend = !!st.didResend;
                NexorNative.recordAndNext("OTP SENT", wasResend ? "SMS OTP sent + resent" : "SMS OTP sent", wasResend ? 10000 : 1800);
                return;
            }
            if (Date.now() - st.lastActionAt > 30000) NexorNative.recordAndNext("TIMEOUT", "OTP confirmation timed out", 1300);
        }
    }

    setInterval(tick, 400);
})();
