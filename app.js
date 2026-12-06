const $ = (s) => document.querySelector(s);
const Engine = window.MetaVaultEngine;

const accept = {
  image: 'image/jpeg,image/png,image/webp',
  audio: 'audio/mpeg,.mp3',
  video: 'video/mp4,video/quicktime,.mp4,.mov,.m4v',
  pdf: 'application/pdf,.pdf',
  office: '.docx,.xlsx,.pptx,application/vnd.openxmlformats-officedocument.wordprocessingml.document,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/vnd.openxmlformats-officedocument.presentationml.presentation'
};

const hints = {
  image: 'JPG, PNG or WEBP. Lossless segment/chunk removal runs locally in your browser.',
  audio: 'MP3 files. Strips ID3v1 and ID3v2 tags without re-encoding audio frames.',
  video: 'MP4 or MOV files. Inspects container metadata locally (use Android app to clean/edit).',
  pdf: 'PDF documents. Inspects Info dictionary & XMP locally (use Android app to clean/edit).',
  office: 'DOCX, XLSX or PPTX. Inspects docProps XML locally (use Android app to clean/edit).'
};

let activeType = 'image';
let entries = []; // { id, file, bytes, inspection, previewUrl }
let activeId = null;
let cleanedOutputs = []; // { name, blob, detail, beforeCount, afterCount, origSize }

const input = $('#fileInput');
const drop = $('#dropzone');
const processBtn = $('#process');
const preserve = $('#preserve');
const format = $('#format');
const quality = $('#quality');
const qualityVal = $('#qualityVal');
const qualityWrap = $('#qualityWrap');

function showNotice(msg) {
  const n = $('#notice');
  n.textContent = msg;
  n.classList.remove('hidden');
  n.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}
function hideNotice() { $('#notice').classList.add('hidden'); }
function humanSize(n) {
  if (n < 1024) return `${n} B`;
  if (n < 1048576) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1048576).toFixed(2)} MB`;
}
function setProgress(p, label) {
  $('#progressWrap').classList.remove('hidden');
  $('#progressBar').style.width = `${p}%`;
  $('#progressPct').textContent = `${p}%`;
  $('#progressText').textContent = label;
}
function clearProgress() {
  $('#progressWrap').classList.add('hidden');
  $('#progressBar').style.width = '0%';
}

function clearAll() {
  for (const e of entries) if (e.previewUrl) URL.revokeObjectURL(e.previewUrl);
  entries = [];
  activeId = null;
  cleanedOutputs = [];
  input.value = '';
  $('#fileList').replaceChildren();
  $('#fileListWrap').classList.add('hidden');
  $('#inspectorPanel').classList.add('hidden');
  $('#result').classList.add('hidden');
  drop.classList.remove('hidden');
  processBtn.disabled = true;
  hideNotice();
  clearProgress();
}

document.querySelectorAll('.type-card').forEach((btn) =>
  btn.addEventListener('click', () => {
    document.querySelectorAll('.type-card').forEach((x) => {
      x.classList.remove('active');
      x.setAttribute('aria-pressed', 'false');
    });
    btn.classList.add('active');
    btn.setAttribute('aria-pressed', 'true');
    activeType = btn.dataset.type;
    input.accept = accept[activeType] || '*/*';
    $('#dropHint').textContent = hints[activeType] || '';
    clearAll();
  })
);

function updateOptionsAvailability() {
  const cleanableEntries = entries.filter((e) => e.inspection.canCleanLossless);
  const hasImage = cleanableEntries.some((e) => e.inspection.canConvertImage);
  const canProcess = cleanableEntries.length > 0;
  processBtn.disabled = !canProcess;
  processBtn.textContent = !entries.length
    ? 'Clean files'
    : canProcess
      ? `Clean ${cleanableEntries.length} file${cleanableEntries.length > 1 ? 's' : ''}`
      : 'Inspect-only format (cannot clean in browser)';
  preserve.disabled = !hasImage;
  if (!hasImage) preserve.checked = true;
  const converting = hasImage && !preserve.checked;
  format.disabled = !converting;
  qualityWrap.classList.toggle('hidden', !converting || format.value === 'image/png');
  $('#formatHint').textContent = converting
    ? 'Images will be re-encoded in the chosen format without metadata'
    : 'Original format retained (lossless binary strip)';
}

preserve.addEventListener('change', updateOptionsAvailability);
format.addEventListener('change', updateOptionsAvailability);
quality.addEventListener('input', () => { qualityVal.textContent = `${quality.value}%`; });

function renderInspector(entry) {
  const panel = $('#inspectorPanel');
  if (!entry) {
    panel.classList.add('hidden');
    return;
  }
  panel.classList.remove('hidden');
  const { inspection, file } = entry;
  $('#inspectorTitle').textContent = `Metadata in ${file.name}`;
  $('#inspectorSummary').textContent =
    `${inspection.kind.toUpperCase()} · ${inspection.fields.length} field(s) detected` +
    (inspection.sensitiveCount ? ` · ${inspection.sensitiveCount} privacy-sensitive` : '') +
    ` — ${inspection.note}`;

  const container = $('#inspectorGroups');
  container.replaceChildren();
  if (!inspection.fields.length) {
    const p = document.createElement('p');
    p.className = 'meta-empty';
    p.textContent = 'No supported metadata tags or embedded blocks were found in this file.';
    container.appendChild(p);
    return;
  }

  const grouped = new Map();
  for (const f of inspection.fields) {
    if (!grouped.has(f.group)) grouped.set(f.group, []);
    grouped.get(f.group).push(f);
  }
  for (const [groupName, items] of grouped) {
    const box = document.createElement('div');
    box.className = 'meta-group';
    const head = document.createElement('div');
    head.className = 'meta-group-title';
    head.textContent = `${groupName} (${items.length})`;
    box.appendChild(head);

    for (const item of items) {
      const row = document.createElement('div');
      row.className = 'meta-row';
      const k = document.createElement('div');
      k.className = 'meta-key';
      k.textContent = item.key;
      if (item.sensitive) {
        const badge = document.createElement('span');
        badge.className = 'pill-sens';
        badge.textContent = 'Sensitive';
        k.appendChild(badge);
      }
      const v = document.createElement('div');
      v.className = 'meta-val';
      v.textContent = item.value;
      row.append(k, v);
      box.appendChild(row);
    }
    container.appendChild(box);
  }
}

function renderFileList() {
  const list = $('#fileList');
  list.replaceChildren();
  if (!entries.length) {
    $('#fileListWrap').classList.add('hidden');
    drop.classList.remove('hidden');
    renderInspector(null);
    updateOptionsAvailability();
    return;
  }
  drop.classList.add('hidden');
  $('#fileListWrap').classList.remove('hidden');

  for (const entry of entries) {
    const panel = document.createElement('div');
    panel.className = 'file-panel' + (entry.id === activeId ? ' selected' : '');
    panel.addEventListener('click', (ev) => {
      if (ev.target.closest('.remove')) return;
      activeId = entry.id;
      renderFileList();
      renderInspector(entry);
    });

    const thumb = document.createElement('div');
    thumb.className = 'file-icon';
    if (entry.previewUrl) {
      const img = document.createElement('img');
      img.src = entry.previewUrl;
      img.alt = entry.file.name;
      thumb.appendChild(img);
    } else {
      thumb.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5M9 13h6M9 17h6"/></svg>';
    }

    const info = document.createElement('div');
    info.className = 'file-info';
    const b = document.createElement('b');
    b.textContent = entry.file.name;
    const small = document.createElement('small');
    small.textContent = `${humanSize(entry.file.size)} · ${entry.inspection.fields.length} metadata field(s) · ${entry.inspection.canCleanLossless ? 'Cleanable' : 'Inspect only'}`;
    info.append(b, small);

    const status = document.createElement('span');
    status.className = 'ready';
    status.textContent = entry.inspection.canCleanLossless ? 'Ready' : 'View';

    const rm = document.createElement('button');
    rm.className = 'remove';
    rm.type = 'button';
    rm.setAttribute('aria-label', `Remove ${entry.file.name}`);
    rm.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6 6 18"/></svg>';
    rm.addEventListener('click', () => {
      if (entry.previewUrl) URL.revokeObjectURL(entry.previewUrl);
      entries = entries.filter((x) => x.id !== entry.id);
      if (activeId === entry.id) activeId = entries[0]?.id || null;
      renderFileList();
      renderInspector(entries.find((x) => x.id === activeId) || null);
    });

    panel.append(thumb, info, status, rm);
    list.appendChild(panel);
  }
  renderInspector(entries.find((x) => x.id === activeId) || null);
  updateOptionsAvailability();
}

async function addFiles(fileList) {
  const picked = Array.from(fileList || []);
  if (!picked.length) return;
  hideNotice();
  $('#result').classList.add('hidden');
  for (const file of picked) {
    if (file.size > 64 * 1024 * 1024) {
      showNotice(`${file.name} exceeds the 64 MB browser limit.`);
      continue;
    }
    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      const inspection = await Engine.inspectBytes(bytes, file.name, file.type);
      const previewUrl = file.type.startsWith('image/') ? URL.createObjectURL(file) : null;
      const entry = {
        id: `${file.name}-${file.size}-${Date.now()}-${Math.random()}`,
        file,
        bytes,
        inspection,
        previewUrl
      };
      entries.push(entry);
      if (!activeId) activeId = entry.id;
    } catch (err) {
      showNotice(`Could not inspect ${file.name}: ${err.message}`);
    }
  }
  input.value = '';
  renderFileList();
}

input.addEventListener('change', (e) => addFiles(e.target.files));
['dragenter', 'dragover'].forEach((ev) => drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.add('drag'); }));
['dragleave', 'drop'].forEach((ev) => drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.remove('drag'); }));
drop.addEventListener('drop', (e) => addFiles(e.dataTransfer.files));
$('#clearAllFiles').addEventListener('click', clearAll);

$('#copyMetadataBtn').addEventListener('click', async () => {
  const entry = entries.find((x) => x.id === activeId);
  if (!entry) return;
  const payload = JSON.stringify({
    file: entry.file.name,
    kind: entry.inspection.kind,
    sizeBytes: entry.file.size,
    fields: entry.inspection.fields
  }, null, 2);
  try {
    await navigator.clipboard.writeText(payload);
    const btn = $('#copyMetadataBtn');
    btn.textContent = 'Copied!';
    setTimeout(() => { btn.textContent = 'Copy JSON'; }, 1600);
  } catch (err) {
    showNotice('Clipboard access unavailable in this browser.');
  }
});

async function reencodeImage(file, targetMime, q) {
  if (!('createImageBitmap' in window)) throw new Error('Image decoding unavailable in this browser.');
  const bitmap = await createImageBitmap(file);
  const canvas = document.createElement('canvas');
  canvas.width = bitmap.width;
  canvas.height = bitmap.height;
  const ctx = canvas.getContext('2d', { alpha: true });
  if (targetMime === 'image/jpeg') {
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
  }
  ctx.drawImage(bitmap, 0, 0);
  bitmap.close();
  const blob = await new Promise((resolve, reject) =>
    canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('Format unsupported by browser.'))), targetMime, targetMime === 'image/png' ? undefined : q)
  );
  return new Uint8Array(await blob.arrayBuffer());
}

function outputExt(mime, origName) {
  if (mime === 'image/jpeg') return 'jpg';
  if (mime === 'image/png') return 'png';
  if (mime === 'image/webp') return 'webp';
  return origName.split('.').pop().toLowerCase() || 'bin';
}

function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 2500);
}

processBtn.addEventListener('click', async () => {
  const targets = entries.filter((e) => e.inspection.canCleanLossless);
  if (!targets.length) return;
  hideNotice();
  processBtn.disabled = true;
  processBtn.innerHTML = '<span class="spinner" aria-hidden="true"></span>Cleaning…';
  $('#result').classList.add('hidden');
  cleanedOutputs = [];

  try {
    const notes = new Set();
    for (let i = 0; i < targets.length; i++) {
      const entry = targets[i];
      setProgress(Math.round(((i + 0.2) / targets.length) * 100), `Cleaning ${entry.file.name}…`);
      let outBytes, outMime, outExt, note;

      if (!preserve.checked && entry.inspection.canConvertImage) {
        outMime = format.value;
        outExt = outputExt(outMime, entry.file.name);
        outBytes = await reencodeImage(entry.file, outMime, Number(quality.value) / 100);
        note = `Image re-encoded to ${outExt.toUpperCase()} without embedded metadata.`;
      } else {
        const res = await Engine.cleanLosslessBytes(entry.bytes, entry.file.name, entry.file.type);
        outBytes = res.bytes;
        outMime = entry.file.type || 'application/octet-stream';
        outExt = entry.file.name.includes('.') ? entry.file.name.split('.').pop() : outputExt(outMime, entry.file.name);
        note = res.note;
      }
      notes.add(note);

      // Re-inspect cleaned output to verify removal!
      const verified = await Engine.inspectBytes(outBytes, `clean.${outExt}`, outMime);
      const outName = entry.file.name.replace(/\.[^.]+$/, '') + '.clean.' + outExt;
      cleanedOutputs.push({
        name: outName,
        blob: new Blob([outBytes], { type: outMime }),
        beforeCount: entry.inspection.fields.length,
        afterCount: verified.fields.length,
        origSize: entry.file.size,
        outSize: outBytes.length
      });
      setProgress(Math.round(((i + 1) / targets.length) * 100), `Verified ${outName}`);
    }

    const list = $('#resultItems');
    list.replaceChildren();
    for (const item of cleanedOutputs) {
      const card = document.createElement('div');
      card.className = 'result-item';
      const head = document.createElement('div');
      head.className = 'result-item-head';
      const title = document.createElement('b');
      title.textContent = item.name;
      const meta = document.createElement('span');
      meta.className = 'result-item-meta';
      meta.textContent = `${humanSize(item.origSize)} → ${humanSize(item.outSize)} · ${item.beforeCount} detected → ${item.afterCount} remaining`;
      head.append(title, meta);

      const dl = document.createElement('button');
      dl.className = 'download-btn compact';
      dl.type = 'button';
      dl.textContent = `Download ${item.name}`;
      dl.addEventListener('click', () => downloadBlob(item.blob, item.name));

      card.append(head, dl);
      list.appendChild(card);
    }

    $('#resultTitle').textContent = cleanedOutputs.length === 1 ? 'Your file is clean & verified' : `${cleanedOutputs.length} clean files verified`;
    $('#resultSub').textContent = 'Each output was re-inspected locally. Originals were untouched.';
    $('#report').textContent = Array.from(notes).join(' ');
    $('#result').classList.remove('hidden');
  } catch (err) {
    showNotice('Could not process file: ' + err.message);
    clearProgress();
  } finally {
    updateOptionsAvailability();
  }
});
