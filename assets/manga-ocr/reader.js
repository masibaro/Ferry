"use strict";

let engine, pending, running = false;

async function localAsset(path) {
    const response = await fetch(path);
    if (!response.ok) throw new Error("Missing packaged OCR asset");
    return response;
}

async function openEngine() {
    // Load through the owning WebView; the worker does not make HTTP requests.
    const files = ["worker.min.js", "tesseract-core-lstm.wasm.js", "kor.traineddata.gz", "eng.traineddata.gz"];
    const assets = await Promise.all(files.map(async file => (await localAsset(file)).arrayBuffer()));
    const corePath = URL.createObjectURL(new Blob([assets[1]], {type: "application/javascript"}));
    const models = assets.slice(2).map(data => URL.createObjectURL(new Blob([data])));
    const languagePath = new URL(".", location.href).href;
    const urls = Object.fromEntries(files.slice(2).map((file, i) => [languagePath + file, models[i]]));
    const workerPath = URL.createObjectURL(new Blob([
        `const modelUrls = ${JSON.stringify(urls)};
         const fetchModel = self.fetch.bind(self);
         self.fetch = path => Object.prototype.hasOwnProperty.call(modelUrls, path)
             ? fetchModel(modelUrls[path])
             : Promise.reject(new Error("Unexpected OCR worker request"));`,
        assets[0]
    ], {type: "application/javascript"}));
    try {
        const worker = await new Promise((resolve, reject) => {
            Tesseract.createWorker(["kor", "eng"], Tesseract.OEM.LSTM_ONLY, {
                workerPath,
                corePath: `${corePath}#core.js`,
                langPath: languagePath,
                workerBlobURL: false,
                cacheMethod: "none",
                errorHandler: reject,
            }).then(resolve, reject);
        });
        await worker.setParameters({ tessedit_pageseg_mode: Tesseract.PSM.SPARSE_TEXT });
        return worker;
    } finally {
        URL.revokeObjectURL(workerPath);
        URL.revokeObjectURL(corePath);
        models.forEach(url => URL.revokeObjectURL(url));
    }
}

async function readPage(id) {
    pending = id;
    if (running) return;
    running = true;
    try {
        while (pending !== undefined) {
            const current = pending;
            pending = undefined;
            try {
                if (!engine) engine = openEngine();
                const worker = await engine;
                if (pending !== undefined) continue;
                const response = await fetch(`page/${current}.png`);
                if (!response.ok) throw new Error("Page is no longer available");
                const pixels = new Uint8Array(await response.arrayBuffer());
                if (pending !== undefined) continue;
                const { data } = await worker.recognize(pixels, {}, { blocks: true, text: false });
                const lines = (data.blocks || []).flatMap(block => block.paragraphs.flatMap(
                    paragraph => paragraph.lines.map(line => ({
                        text: line.text.trim(),
                        confidence: line.confidence,
                        box: line.bbox
                    }))
                )).filter(line => line.text).slice(0, 250);
                FerryOcr.complete(current, JSON.stringify(lines), false);
            } catch (_) {
                FerryOcr.complete(current, "", true);
            }
        }
    } finally {
        running = false;
    }
}
