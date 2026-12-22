// Work around JavaFX WebKit drawing isolated Arabic glyphs. Only the generated
// CSS content uses presentation forms. Selection and search use the original text.
(() => {
    if (!document.body) return null;

    // Arabic Presentation Forms-B lists isolated, final, initial and medial
    // forms in that order. Some letters have only the first one or two.
    const forms = new Map();
    for (let code = 0xfe80; code <= 0xfefc; code++) {
        const glyph = String.fromCharCode(code);
        const letter = glyph.normalize("NFKC");
        forms.set(letter, (forms.get(letter) || "") + glyph);
    }
    forms.set("ـ", "ــــ"); // tatweel joins on both sides

    function shape(word) {
        // Marks belong to the preceding letter and do not prevent joining.
        const letters = Array.from(word.matchAll(/(ل[اأإآ]|[ء-غـ-ي])(\p{M}*)/gu));
        let joined = false;
        return letters.map(([, letter, marks], i) => {
            const variants = forms.get(letter);
            const next = forms.get(letters[i + 1]?.[1]);
            const forward = variants.length === 4 && next && next.length > 1;
            const glyph = variants[(joined ? 1 : 0) + (forward ? 2 : 0)];
            joined = forward;
            return glyph + marks;
        }).join("");
    }

    const style = document.createElement("style");
    style.textContent = `
        .iped-ar-word { position:relative; white-space:nowrap; -webkit-text-fill-color:transparent; }
        .iped-ar-word::before { content:attr(data-form); position:absolute; right:0; top:0;
            -webkit-text-fill-color:currentColor; pointer-events:none; }
    `;
    const replacements = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    // Bound the extra DOM work on the FX thread for unusually large messages.
    let remaining = 10000;
    let node = walker.nextNode();
    while (node && remaining > 0) {
        const original = node;
        node = walker.nextNode();
        const text = original.data;
        if (!/[ء-غـ-ي]/u.test(text) || original.parentElement.closest(
                ".ipedtheme,script,style,textarea,select,svg,math,noscript")) continue;

        const wrapper = document.createElement("span");
        let start = 0;
        for (const match of text.matchAll(/[ء-غـ-ي][ء-غـ-ي\p{M}]*/gu)) {
            const word = match[0];
            if (word.length < 2 || word.length > 128) continue;
            const span = document.createElement("span");
            span.className = "iped-ar-word";
            span.dataset.form = shape(word);
            span.textContent = word;
            wrapper.append(text.slice(start, match.index), span);
            start = match.index + word.length;
            if (--remaining === 0) break;
        }
        if (start) {
            wrapper.append(text.slice(start));
            original.replaceWith(wrapper);
            replacements.push([wrapper, original]);
        }
    }
    // Keep the header and the message on the same right edge, even when an
    // image, table or unbreakable line makes the mail wider than the viewport.
    const body = document.body;
    if (body.hasAttribute("data-iped-rtl") && !body.ipedMailLayout) {
        body.ipedMailLayout = true;
        body.style.setProperty("width", "fit-content", "important");
        body.style.setProperty("height", "auto", "important");
        body.style.minWidth = "100%";
        body.style.boxSizing = "border-box";
        body.style.overflowWrap = "anywhere";

        // WebKit draws missing images' alt text as one unbreakable box. Measure
        // the visible fallbacks before changing any table to avoid repeated layout.
        const wrapFallbacks = () => {
            const images = Array.from(body.querySelectorAll("td img[alt]:not([width])"));
            const missing = images.filter(image => image.alt && image.complete && !image.naturalWidth
                    && image.offsetWidth && getComputedStyle(image).visibility === "visible");
            for (const image of missing) {
                const alt = document.createElement("span");
                alt.textContent = image.alt;
                image.replaceWith(alt);
            }
        };
        const layout = () => {
            // WebKit overlays the vertical scrollbar without reducing the viewport.
            body.style.paddingRight = "";
            if (body.scrollHeight > window.innerHeight) body.style.paddingRight = "18px";
            window.scrollTo(body.scrollWidth, window.scrollY);
        };
        wrapFallbacks();
        layout();
        window.addEventListener("resize", layout);
        if (document.readyState !== "complete") {
            window.addEventListener("load", () => {
                wrapFallbacks();
                layout();
            }, { once: true });
        }
    }

    if (!replacements.length) return null;
    document.head.append(style);
    return { restore() {
        for (const [wrapper, original] of replacements) wrapper.replaceWith(original);
        style.remove();
    } };
})()
