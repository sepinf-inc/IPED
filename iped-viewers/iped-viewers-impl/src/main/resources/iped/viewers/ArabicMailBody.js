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

    function shape(word, parts) {
        const partAt = index => parts.find(part => index >= part.start && index < part.end);
        const letters = Array.from(word.matchAll(/[ء-غـ-ي]\p{M}*/gu), match => ({
            letter: match[0][0], marks: match[0].slice(1), index: match.index
        }));
        for (let i = 0; i + 1 < letters.length; i++) {
            const current = letters[i], next = letters[i + 1];
            if (current.letter === "ل" && !current.marks && /[اأإآ]/u.test(next.letter)
                    && partAt(current.index) === partAt(next.index)) {
                current.letter += next.letter;
                current.marks = next.marks;
                letters.splice(i + 1, 1);
            }
        }
        let joined = false;
        letters.forEach(({ letter, marks, index }, i) => {
            const variants = forms.get(letter);
            const next = forms.get(letters[i + 1]?.letter);
            const forward = variants.length === 4 && next && next.length > 1;
            const glyph = variants[(joined ? 1 : 0) + (forward ? 2 : 0)];
            joined = forward;
            partAt(index).form += glyph;
            for (let j = 0; j < marks.length; j++) {
                partAt(index + letter.length + j).form += marks[j];
            }
        });
    }

    const style = document.createElement("style");
    style.textContent = `
        .iped-ar-word { position:relative; white-space:nowrap; -webkit-text-fill-color:transparent; }
        .iped-ar-word::before { content:attr(data-form); position:absolute; right:0; top:0;
            -webkit-text-fill-color:currentColor; pointer-events:none; }
    `;
    const replacements = [];
    const fragments = new Map();
    // Bound the extra DOM work on the FX thread for unusually large messages.
    let remaining = 10000;
    let run = [];
    function flush() {
        if (!run.length || !remaining) {
            run = [];
            return;
        }
        let text = "";
        const nodes = run.map(node => {
            const start = text.length;
            text += node.data;
            return { node, start, end: text.length };
        });
        let first = 0;
        for (const match of text.matchAll(/[ء-غـ-ي][ء-غـ-ي\p{M}]*/gu)) {
            const word = match[0];
            if (word.length < 2 || word.length > 128) continue;
            while (nodes[first].end <= match.index) first++;
            let last = first;
            while (last < nodes.length && nodes[last].start < match.index + word.length) last++;
            const parts = nodes.slice(first, last).filter(node => node.end > node.start)
                    .map(node => ({
                        node: node.node,
                        start: Math.max(node.start, match.index) - match.index,
                        end: Math.min(node.end, match.index + word.length) - match.index,
                        offset: Math.max(match.index - node.start, 0),
                        form: ""
                    }));
            shape(word, parts);
            for (const part of parts) {
                if (!fragments.has(part.node)) fragments.set(part.node, []);
                fragments.get(part.node).push({ start: part.offset, end: part.offset + part.end - part.start,
                    form: part.form });
            }
            if (--remaining === 0) break;
        }
        run = [];
    }
    const stack = Array.from(document.body.childNodes).reverse().map(node => ({ node, exit: false }));
    while (stack.length && remaining) {
        const { node, exit } = stack.pop();
        if (exit) {
            flush();
        } else if (node.nodeType === Node.TEXT_NODE) {
            run.push(node);
        } else if (node.nodeType === Node.ELEMENT_NODE) {
            if (node.matches(".ipedtheme,script,style,textarea,select,svg,math,noscript,"
                    + "br,wbr,img,input,hr,iframe,object,embed,canvas,video,audio")) {
                flush();
                continue;
            }
            const display = getComputedStyle(node).display;
            const boundary = display !== "inline" && display !== "contents";
            if (boundary) {
                flush();
                stack.push({ node, exit: true });
            }
            for (let child = node.lastChild; child; child = child.previousSibling) {
                stack.push({ node: child, exit: false });
            }
        }
    }
    flush();
    for (const [original, words] of fragments) {
        const text = original.data;
        const wrapper = document.createElement("span");
        let start = 0;
        for (const word of words) {
            const span = document.createElement("span");
            span.className = "iped-ar-word";
            span.dataset.form = word.form;
            span.textContent = text.slice(word.start, word.end);
            wrapper.append(text.slice(start, word.start), span);
            start = word.end;
        }
        wrapper.append(text.slice(start));
        original.replaceWith(wrapper);
        replacements.push([wrapper, original]);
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
