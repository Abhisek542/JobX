# JobX UI Audit (web + mobile)

Date: 2026-12-12 · Commit: `a25f038`

> **Status:** every issue is fixed. H1–H5, H7, M1, M2, M3 and M6 are on `task/UI_Audit` (PR #61), H6, H8 and L6 on `task/ui-loading-states` (PR #62), M4, M5 and M7–M14 on `task/ui-medium-fixes` (PR #63), and the other low items on `task/ui-low-fixes`, each stacked on the one before. The findings, screenshots and line numbers below describe the code **before** those fixes.

## Summary

36 issues: **8 high, 14 medium, 14 low**. Desktop is in good shape above ~1600px. Phones and laptops are not:

- On phones, the sign-in card is cut off at the screen edge, the side panels are misplaced, and the toast covers the buttons.
- On ordinary laptops (1281–1440px wide) the search box shrinks to 82–133px.
- At every size, "Request a company" has a 24px-wide input.

**Two causes explain much of the mobile damage.** Several phone `@media` blocks come *before* the base rules they are meant to override, so the base rule wins (H2, M1). And form/button styles written for one context leak into another (H3, H4).

## Method

- Production build, driven with Playwright. Phones and tablets: WebKit (Safari's engine), plus touch-emulated Chromium for the targeted checks. Desktop: Chromium.
- Sizes: 320, 390, 768, 1024, 1280, 1440, 1920 and phone landscape (844×390). Both themes at 390 and 1440; light only elsewhere.
- Screens: landing, login, register, dashboard, matches, watchlist, profile, and their overlays plus empty, loading and error states. 156 captures, each with an overflow/tap-size check and an axe accessibility scan.
- The API was mocked with realistic data (long job titles, long board URLs). No database or production service was touched.
- For H1–H5 and M2, a trial CSS fix was injected and re-measured. Those are marked **fix verified**.

**Not covered:** a real iPhone or Android device, the on-screen keyboard, screen readers, Firefox, and the live site. The four-step add-company flow was only checked at its first step, because the beta hides it.

---

## High: blocks or breaks a main task

### H1. Sign-in / create-account card is cut off on phones
Both `/login` and the landing page dialog. The card stays 440px wide on every phone, so it is clipped below ~430px of width, with the overflow on one or both sides. At 360px, 72px is lost on the left, including the start of every label, and that side **cannot be scrolled to**.

![Login at 320 and 360px](ui-audit-images/01-login-clipped.png)

- Cause: `.lp-modal` is a grid with an automatic column, which grows to the card's 440px, so `max-width: 100%` limits nothing. [_landing.scss:1360](../jobx-frontend/src/styles/_landing.scss#L1360)
- Fix: `grid-template-columns: minmax(0, 1fr); justify-items: center`. **Fix verified** at 320, 360 and 390.

### H2. Dashboard side panels are misplaced at 1280px and below
Search preferences and Watchlist health are stuck to the left edge at a fixed 330px, after an 86px gap. On a tablet, half the screen beside them is empty. At 320px they make the whole page scroll sideways.

![Rail at 390 and 768px](ui-audit-images/02-rail-misplaced.png)

- Cause: the responsive `.rail` rules are in `_layout.scss`, but `_rail.scss` loads later and its base rule wins. [_rail.scss:6](../jobx-frontend/src/styles/_rail.scss#L6), [_layout.scss:444](../jobx-frontend/src/styles/_layout.scss#L444)
- Fix: move the responsive `.rail` rules to the end of `_rail.scss`. **Fix verified** at 390.

### H3. "Request a company" input is 24px wide, at every screen size
You cannot see what you type. During the beta this is the only way to ask for a company that is not listed.

![Request field](ui-audit-images/03-request-field.png)

- Cause: `.btn-outline` has `width: 100%`, so the button takes the whole row. [_base.scss:115](../jobx-frontend/src/styles/_base.scss#L115)
- Fix: `.cc-request-row .btn { width: auto }`. **Fix verified** (input becomes 272px at 390).

### H4. Work mode checkboxes disappear when ticked in Safari's engine
In WebKit, ticked boxes shrink to 0px wide, so "Remote" and "Hybrid" look as if they have no checkbox at all. Chromium shows them, but unevenly spaced, with "On-site" broken over two lines.

![Work mode](ui-audit-images/06-work-mode-ios.png)

- Cause: the text-input rule `.field input { width: 100% }` also applies to checkboxes. [_base.scss:173](../jobx-frontend/src/styles/_base.scss#L173)
- Fix: exclude checkboxes from that rule and give them a fixed size. **Fix verified** in WebKit.

### H5. Toast covers the buttons under it on phones
The toast can only use half the screen width, so a long title wraps into a tall block (242×179px at 390). In the job drawer it sits on top of **Mark applied** and **Open posting** right after you tap Mark applied, and stays for 6 seconds.

![Toast](ui-audit-images/05-toast-covers-ui.png)

- Cause: `left: 50%` with automatic width. [_overlays.scss:272](../jobx-frontend/src/styles/_overlays.scss#L272)
- Fix: `width: max-content; max-width: calc(100vw - 32px)` (width **fix verified**). Also shorten the title to one line and raise the toast above the drawer footer.

### H6. Search box is nearly unusable on common laptop widths
The Dashboard search box width, with a typical email address signed in:

| Window | 1281 | 1366 | 1440 | 1536 | 1920 |
|---|---|---|---|---|---|
| Search box | **82px** | **96px** | **133px** | 194px | 373px |

![Dashboard at 1281px](ui-audit-images/04-search-squeezed.png)

- Cause: the empty spacer takes as much room as the search box, and the account name and email never shrink. The longer the email, the smaller the search. [_layout.scss:288](../jobx-frontend/src/styles/_layout.scss#L288)
- Fix: give the search a minimum width (~280px), drop the spacer when search is shown, and hide the name/email below ~1600px. The sidebar already shows them.

### H7. Sign out is missing when the sidebar is collapsed, or on a short screen
- **Collapsed:** the sign-out icon is hidden, leaving an invisible 8×8px button. [_layout.scss:223](../jobx-frontend/src/styles/_layout.scss#L223)
- **Phone landscape:** the menu is 562px tall in a 390px screen and cannot scroll, so Collapse and Sign out are unreachable. [_layout.scss:18](../jobx-frontend/src/styles/_layout.scss#L18)

![Landscape menu](ui-audit-images/07-landscape-nav.png)

- Fix: hide only the account text when collapsed, and use `overflow-y: auto` on the sidebar.

### H8. Loading and failed requests look like real, empty data
While data loads, or after it fails, the app states things that are not true:
- Watchlist health: a green **"Healthy · 0/0"**, even when the request failed.
- Search preferences: "No keywords set", "Any experience".
- Sidebar and Profile: "No boards watched yet".
- Watchlist page: four zeros and an empty list, with no loading indicator.

A returning user on a slow first load would think their setup was lost. It also breaks the project's own honesty rule.

![Loading and error](ui-audit-images/09-loading-as-empty.png)

- Cause: these views check "is the list empty", not "has it loaded". [watchlist.store.ts:54](../jobx-frontend/src/app/core/services/watchlist.store.ts#L54) and [:86](../jobx-frontend/src/app/core/services/watchlist.store.ts#L86)
- Fix: separate loading and error states for the health card, preferences card, sidebar box, Watchlist and Profile. Show "–" in the counts until loaded.

---

## Medium: works, but clearly poor

| # | Where | Problem | Fix |
|---|---|---|---|
| M1 | Mobile | **The phone layout for cards never applies.** `.card-top`, `.card-actions`, `.logo`, `.empty`, `.pagination` and the compact row are defined *after* the phone block at [_feed.scss:262](../jobx-frontend/src/styles/_feed.scss#L262). The intended two-column buttons with full-width "View details" never show; it sits alone on the left. `.kv` has a similar conflict with `_overlays.scss`: the stacked phone layout keeps its 10px row padding. | Move the phone block to the end of `_feed.scss` |
| M2 | Both | In "By company", the company header does not stay visible on scroll as intended. | `.cgroup { overflow: clip }`, **fix verified** on desktop. On phones also set `top` to the 65px bar height. [_feed.scss:149](../jobx-frontend/src/styles/_feed.scss#L149) |
| M3 | Mobile | Long board addresses run out of the Watchlist card and the page scrolls sideways (407px on a 390px screen). | `overflow-wrap: anywhere` and `max-width: 100%` at [_watchlist.scss:40](../jobx-frontend/src/styles/_watchlist.scss#L40) |
| M4 | Mobile | No **Log in** button at the top of the landing page (hidden at 640px and below). The only one is at the very bottom, about 9,000px down. [_landing.scss:1650](../jobx-frontend/src/styles/_landing.scss#L1650) | Keep Log in; drop the theme button if space is tight |
| M5 | Mobile | The first job starts ~380px down the Dashboard, and ~465px on Matches. Search, theme/add buttons, pills and view/sort take four rows. Cards are ~410–520px tall, so you see about one job per screen. | Move theme and add into the top bar; put the score beside the title |
| M6 | Mobile | The hidden menu casts a grey shadow down the left edge of every page. | Apply the shadow only to `.sidebar.open`. [_layout.scss:471](../jobx-frontend/src/styles/_layout.scss#L471) |
| M7 | Mobile | Menu keyboard/focus problems: while closed, its 7 controls still take Tab focus off-screen; Esc does not close it; the page behind still scrolls; the button does not announce open/closed. | `visibility: hidden` when closed, Esc handler, scroll lock, `aria-expanded` |
| M8 | Mobile | "Collapse" is offered inside the phone menu. It leaves a 264px panel of bare icons, hides sign out, and is remembered. | Hide it, and ignore the collapsed state, at 900px and below |
| M9 | Mobile | Form fields under 16px make iOS Safari zoom in on focus: login and register (14–14.5px), company request (13.5px), sort menu (12.5px), landing demo. | 16px on touch screens |
| M10 | Both | **Low text contrast in light mode** (the minimum is 4.5:1). Secondary text 2.6–3.1, green "Strong match"/"Applied" 3.0–3.4, red exclude chips and the Remove button 3.9. Dark mode: only secondary text fails (3.3–3.8). | Darken `--faint`, `--good`, `--bad` in light and lighten `--faint` in dark. [_tokens.scss:33](../jobx-frontend/src/styles/_tokens.scss#L33) |
| M11 | Both | Controls with no accessible name: the phone "+" button, and every sidebar link and the expand button when collapsed. Collapsed icons have no tooltip either. | Add `aria-label` and `title` |
| M12 | Desktop | Sort drops alone onto a second row between 1281 and ~1500px, and on tablets. | Shorten labels, or make the view toggle icon-only there |
| M13 | Both | Clicking outside Search preferences discards unsaved edits without asking. | Confirm, or ignore outside clicks once edited |
| M14 | Both | Out-of-date text. Watchlist says Rippling and BambooHR can't be read, but both are supported. Profile says title hits "count double" and exclude words "drop the role entirely"; the preferences form describes different, current rules. [watchlist.page.ts:197](../jobx-frontend/src/app/features/watchlist/watchlist.page.ts#L197), [profile.page.ts:60](../jobx-frontend/src/app/features/profile/profile.page.ts#L60) | Update the copy |

---

## Low: polish

| # | Where | Problem |
|---|---|---|
| L1 | Both | Separator dots are left hanging at the start or end of lines when job details wrap. |
| L2 | Both | Sign in and register look like two different products: `/login` is a dialog on a blank page, `/register` is a full illustrated page. |
| L3 | Both | Developer wording shown to users: "GET /matches doesn't return them", "the API returns no health value", "7-day token", Match ID, User ID. |
| L4 | Both | Name is written both "JobX" (logo, landing) and "Jobx" (everywhere else). The collapsed logo is "j", while sign-in uses "X". |
| L5 | Desktop | In Choose companies, the "Watching" tag overlaps platform names such as SmartRecruiters and SuccessFactors, and long names cut to "Cogniza…". |
| L6 | Desktop | While loading, the main button says "Add company", then changes to "Choose companies". |
| L7 | Both | Dark mode does not tell the browser: with a light system theme, native controls and scrollbars stay light. The phone browser bar is always the light colour. Set `color-scheme` and update `theme-color`. |
| L8 | Both | Small tap targets on phones: close (26×31), sign out (23×28), Edit (23×18), View all (48×18), job title (23 high), keyword remove (20×20). |
| L9 | Both | "None" for exclude words is shown in red, like an error. |
| L10 | Both | "Edit" is not underlined but "View all" beside it is. |
| L11 | Both | Dashboard has no main heading, and Register has no main landmark (screen-reader navigation). |
| L12 | Both | "Refresh issue · last tried 5…" is cut off in the health card, hiding the time. |
| L13 | Mobile | Landing: strike-through lines run between the lines of two-line promises instead of through the text. |
| L14 | Mobile | At 320px "Company" in the view toggle touches its icon and border, and the search hint text is cut off. |

---

## Suggested order

1. **Quick CSS fixes, one PR:** H1–H5, H7, M1, M2, M3, M6. Mostly a few lines each. M1 switches on phone styles that have never been seen live, so check every card state after it.
2. **Top bar and phone header:** H6, M4, M5, M8, M12.
3. **Loading and error states:** H8, L6.
4. **Accessibility:** M7, M9, M10, M11, L7, L8, L11.
5. **Copy and consistency:** M13, M14, and the remaining low items.

To stop these coming back, add a small Playwright check at 320, 390, 768 and 1366px that fails on sideways scrolling or anything past the screen edge. It would have caught H1, H2 and M3.
