/* MetaVault Browser Metadata Engine — 100% local binary inspection & lossless cleaning. */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.MetaVaultEngine = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const tdUtf8 = new TextDecoder('utf-8', { fatal: false });
  const tdLatin1 = new TextDecoder('latin1', { fatal: false });
  const tdUtf16Be = new TextDecoder('utf-16be', { fatal: false });
  const tdUtf16Le = new TextDecoder('utf-16le', { fatal: false });

  function u16be(b, o) { return (b[o] << 8) | b[o + 1]; }
  function u16le(b, o) { return b[o] | (b[o + 1] << 8); }
  function u32be(b, o) { return ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0; }
  function u32le(b, o) { return (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0; }
  function ascii(b, o, len) {
    let s = '';
    const end = Math.min(b.length, o + len);
    for (let i = o; i < end; i++) s += String.fromCharCode(b[i]);
    return s;
  }

  function cleanText(str) {
    if (!str) return '';
    return String(str).replace(/\u0000+/g, '').trim();
  }

  function isSensitiveKey(key) {
    return /gps|location|lat|lon|altitude|author|artist|creator|owner|serial|camera|make|model|software|date|time|comment|prompt|parameters|workflow|company|manager|producer|copyright|c2pa|xmp|iptc/i.test(key);
  }

  function groupForKey(key) {
    if (/gps|location|lat|lon|altitude/i.test(key)) return 'Location & GPS';
    if (/c2pa/i.test(key)) return 'Content Credentials (C2PA)';
    if (/xmp/i.test(key)) return 'XMP Metadata';
    if (/iptc/i.test(key)) return 'IPTC Metadata';
    if (/camera|make|model|lens|serial|owner|exposure|aperture|iso|focal|flash|orientation/i.test(key)) return 'Camera & Capture';
    if (/date|time|created|modified/i.test(key)) return 'Dates & Timestamps';
    if (/title|artist|album|author|creator|producer|company|manager|copyright|subject|keywords|description|comment|genre|year|publisher|encoder|software|application|prompt|parameters|workflow/i.test(key)) {
      return 'Author, Title & Software';
    }
    return 'Container & Other';
  }

  function field(key, value, group) {
    const val = cleanText(value);
    if (!val) return null;
    return {
      key,
      value: val.length > 500 ? val.slice(0, 500) + '…' : val,
      group: group || groupForKey(key),
      sensitive: isSensitiveKey(key)
    };
  }

  function addField(list, key, value, group) {
    const f = field(key, value, group);
    if (f) list.push(f);
  }

  function detectKind(name, mime, bytes) {
    if (bytes && bytes.length >= 4) {
      if (bytes[0] === 0xff && bytes[1] === 0xd8) return 'jpeg';
      if (bytes.length >= 8 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) return 'png';
      if (bytes.length >= 12 && ascii(bytes, 0, 4) === 'RIFF' && ascii(bytes, 8, 4) === 'WEBP') return 'webp';
      if (ascii(bytes, 0, 4) === '%PDF') return 'pdf';
      if (ascii(bytes, 0, 3) === 'ID3') return 'mp3';
      if (bytes.length >= 12 && ascii(bytes, 4, 4) === 'ftyp') return 'mp4';
      if (bytes[0] === 0x50 && bytes[1] === 0x4b && bytes[2] === 0x03 && bytes[3] === 0x04) {
        const ext = (name || '').split('.').pop().toLowerCase();
        if (ext === 'docx' || ext === 'xlsx' || ext === 'pptx') return 'office';
      }
    }
    const ext = (name || '').split('.').pop().toLowerCase();
    const m = (mime || '').toLowerCase();
    if (m === 'image/jpeg' || ext === 'jpg' || ext === 'jpeg') return 'jpeg';
    if (m === 'image/png' || ext === 'png') return 'png';
    if (m === 'image/webp' || ext === 'webp') return 'webp';
    if (m === 'audio/mpeg' || ext === 'mp3') return 'mp3';
    if (m === 'application/pdf' || ext === 'pdf') return 'pdf';
    if (m.startsWith('video/') || ['mp4', 'mov', 'm4v', 'm4a'].includes(ext)) return 'mp4';
    if (['docx', 'xlsx', 'pptx'].includes(ext)) return 'office';
    return 'unsupported';
  }

  // ---------- TIFF / EXIF Parser ----------
  const EXIF_TAGS = {
    0x010f: 'Camera make',
    0x0110: 'Camera model',
    0x0112: 'Orientation',
    0x0131: 'Software',
    0x0132: 'Date modified',
    0x013b: 'Artist',
    0x010e: 'Description',
    0x8298: 'Copyright',
    0x9003: 'Date taken',
    0x9004: 'Date digitized',
    0x9286: 'User comment',
    0xa430: 'Camera owner',
    0xa431: 'Body serial',
    0xa433: 'Lens make',
    0xa434: 'Lens model',
    0xa435: 'Lens serial',
    0xa420: 'Image unique ID',
    0x829a: 'Exposure time',
    0x829d: 'Aperture',
    0x8827: 'ISO',
    0x920a: 'Focal length'
  };

  function parseTiffExif(bytes, offset, length) {
    const out = [];
    const end = Math.min(bytes.length, offset + length);
    if (end - offset < 8) return { fields: out, orientation: 1 };
    const endian = ascii(bytes, offset, 2);
    const le = endian === 'II';
    if (!le && endian !== 'MM') return { fields: out, orientation: 1 };
    const r16 = (p) => (p + 2 <= end ? (le ? u16le(bytes, p) : u16be(bytes, p)) : 0);
    const r32 = (p) => (p + 4 <= end ? (le ? u32le(bytes, p) : u32be(bytes, p)) : 0);
    if (r16(offset + 2) !== 42) return { fields: out, orientation: 1 };

    const typeSize = { 1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 7: 1, 9: 4, 10: 8 };
    let orientation = 1;
    let exifIfdPtr = 0;
    let gpsIfdPtr = 0;
    const gpsData = {};
    const visited = new Set();

    function readValue(type, count, valOffsetField) {
      const sz = typeSize[type] || 1;
      const total = count * sz;
      if (total <= 0 || total > 65536) return null;
      const dataPos = total <= 4 ? valOffsetField : offset + r32(valOffsetField);
      if (dataPos < offset || dataPos + total > end) return null;
      if (type === 2) {
        return cleanText(tdUtf8.decode(bytes.subarray(dataPos, dataPos + count)));
      }
      if (type === 7) {
        // UserComment often starts with ASCII\0\0\0 or UNICODE\0
        if (count >= 8 && ascii(bytes, dataPos, 5) === 'ASCII') {
          return cleanText(tdLatin1.decode(bytes.subarray(dataPos + 8, dataPos + count)));
        }
        return `${count} bytes`;
      }
      if (type === 3) {
        const vals = [];
        for (let i = 0; i < count; i++) vals.push(r16(dataPos + i * 2));
        return count === 1 ? vals[0] : vals;
      }
      if (type === 4) {
        const vals = [];
        for (let i = 0; i < count; i++) vals.push(r32(dataPos + i * 4));
        return count === 1 ? vals[0] : vals;
      }
      if (type === 5 || type === 10) {
        const vals = [];
        for (let i = 0; i < count; i++) {
          let num = r32(dataPos + i * 8);
          let den = r32(dataPos + i * 8 + 4);
          if (type === 10) {
            num = num | 0;
            den = den | 0;
          }
          vals.push(den ? num / den : 0);
        }
        return count === 1 ? vals[0] : vals;
      }
      if (type === 1) return bytes[dataPos];
      return null;
    }

    function readIfd(ifdRel, kind) {
      if (!ifdRel || visited.has(ifdRel)) return;
      visited.add(ifdRel);
      const pos = offset + ifdRel;
      if (pos + 2 > end) return;
      const count = r16(pos);
      for (let i = 0; i < count; i++) {
        const entry = pos + 2 + i * 12;
        if (entry + 12 > end) break;
        const tag = r16(entry);
        const type = r16(entry + 2);
        const cnt = r32(entry + 4);
        const valOff = entry + 8;
        if (kind === 'ifd0' && tag === 0x8769) { exifIfdPtr = r32(valOff); continue; }
        if (kind === 'ifd0' && tag === 0x8825) { gpsIfdPtr = r32(valOff); continue; }
        const val = readValue(type, cnt, valOff);
        if (val === null || val === '') continue;
        if (kind === 'gps') {
          gpsData[tag] = val;
        } else {
          if (tag === 0x0112 && typeof val === 'number') orientation = val;
          const label = EXIF_TAGS[tag];
          if (label) {
            let formatted = Array.isArray(val) ? val.join(', ') : String(val);
            if (tag === 0x829a && typeof val === 'number' && val > 0 && val < 1) {
              formatted = `1/${Math.round(1 / val)}s`;
            } else if (tag === 0x829d && typeof val === 'number') {
              formatted = `f/${Number(val.toFixed(1))}`;
            } else if (tag === 0x920a && typeof val === 'number') {
              formatted = `${Number(val.toFixed(1))} mm`;
            }
            addField(out, label, formatted);
          }
        }
      }
      if (kind === 'ifd0') {
        const nextPtr = r32(pos + 2 + count * 12);
        if (nextPtr) addField(out, 'EXIF Thumbnail', 'Embedded thumbnail IFD present', 'Camera & Capture');
      }
    }

    readIfd(r32(offset + 4), 'ifd0');
    if (exifIfdPtr) readIfd(exifIfdPtr, 'exif');
    if (gpsIfdPtr) {
      readIfd(gpsIfdPtr, 'gps');
      const latArr = gpsData[2], latRef = gpsData[1];
      const lonArr = gpsData[4], lonRef = gpsData[3];
      if (Array.isArray(latArr) && latArr.length >= 3 && Array.isArray(lonArr) && lonArr.length >= 3) {
        let lat = latArr[0] + latArr[1] / 60 + latArr[2] / 3600;
        let lon = lonArr[0] + lonArr[1] / 60 + lonArr[2] / 3600;
        if (latRef === 'S') lat = -lat;
        if (lonRef === 'W') lon = -lon;
        if (Number.isFinite(lat) && Number.isFinite(lon)) {
          addField(out, 'GPS position', `${lat.toFixed(6)}, ${lon.toFixed(6)}`, 'Location & GPS');
        }
      }
      if (typeof gpsData[6] === 'number') {
        const alt = gpsData[5] === 1 ? -gpsData[6] : gpsData[6];
        addField(out, 'GPS altitude', `${alt.toFixed(1)} m`, 'Location & GPS');
      }
      if (gpsData[29]) addField(out, 'GPS date', String(gpsData[29]), 'Location & GPS');
    }
    return { fields: out, orientation };
  }

  // ---------- XMP XML Summary ----------
  function parseXmpXml(xmlText, prefix = 'XMP · ') {
    const out = [];
    if (!xmlText || !xmlText.includes('<')) return out;
    const tagMap = [
      ['dc:creator', 'Author'],
      ['dc:title', 'Title'],
      ['dc:description', 'Description'],
      ['dc:rights', 'Copyright'],
      ['xmp:CreatorTool', 'Creator tool'],
      ['xmp:CreateDate', 'Create date'],
      ['xmp:ModifyDate', 'Modify date'],
      ['photoshop:DateCreated', 'Date created'],
      ['photoshop:City', 'City'],
      ['photoshop:Country', 'Country'],
      ['tiff:Make', 'Camera make'],
      ['tiff:Model', 'Camera model'],
      ['tiff:Software', 'Software'],
      ['exif:GPSLatitude', 'GPS latitude'],
      ['exif:GPSLongitude', 'GPS longitude']
    ];
    for (const [tag, label] of tagMap) {
      const escaped = tag.replace(':', '\\:');
      const elRe = new RegExp(`<${escaped}[^>]*>([\\s\\S]*?)<\\/${escaped}>`, 'i');
      const m = xmlText.match(elRe);
      if (m) {
        const inner = cleanText(m[1].replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' '));
        if (inner) addField(out, prefix + label, inner, 'XMP Metadata');
      } else {
        const attrRe = new RegExp(`${escaped}\\s*=\\s*"([^"]*)"`, 'i');
        const am = xmlText.match(attrRe);
        if (am && cleanText(am[1])) addField(out, prefix + label, cleanText(am[1]), 'XMP Metadata');
      }
    }
    return out;
  }

  // ---------- JPEG ----------
  function scanJpeg(bytes) {
    if (bytes.length < 4 || bytes[0] !== 0xff || bytes[1] !== 0xd8) {
      throw new Error('Invalid JPEG header.');
    }
    const segments = [];
    const fields = [];
    let orientation = 1;
    let pos = 2;
    let sosOffset = -1;

    while (pos < bytes.length) {
      if (bytes[pos] !== 0xff) {
        // Scan until next 0xFF marker or abort cleanly
        break;
      }
      while (pos < bytes.length && bytes[pos] === 0xff) pos++;
      if (pos >= bytes.length) break;
      const marker = bytes[pos++];
      if (marker === 0xd9) { // EOI
        segments.push({ marker, start: pos - 2, end: pos, kind: 'eoi' });
        break;
      }
      if (marker === 0x00 || (marker >= 0xd0 && marker <= 0xd7) || marker === 0x01) {
        segments.push({ marker, start: pos - 2, end: pos, kind: 'standalone' });
        continue;
      }
      if (pos + 2 > bytes.length) throw new Error('Truncated JPEG segment.');
      const len = u16be(bytes, pos);
      if (len < 2 || pos + len > bytes.length) throw new Error('Invalid JPEG segment length.');
      const payloadStart = pos + 2;
      const segEnd = pos + len;
      const segStart = pos - 2;

      if (marker === 0xda) { // SOS
        sosOffset = segStart;
        break;
      }

      if (marker === 0xe1) { // APP1
        if (segEnd - payloadStart >= 6 && ascii(bytes, payloadStart, 6) === 'Exif\0\0') {
          const parsed = parseTiffExif(bytes, payloadStart + 6, segEnd - payloadStart - 6);
          orientation = parsed.orientation;
          addField(fields, 'EXIF block', `${segEnd - payloadStart} bytes`, 'Camera & Capture');
          fields.push(...parsed.fields);
          segments.push({ marker, start: segStart, end: segEnd, kind: 'exif' });
        } else if (segEnd - payloadStart >= 29 && ascii(bytes, payloadStart, 29) === 'http://ns.adobe.com/xap/1.0/\0') {
          const xml = tdUtf8.decode(bytes.subarray(payloadStart + 29, segEnd));
          addField(fields, 'XMP block', `${segEnd - payloadStart} bytes`, 'XMP Metadata');
          fields.push(...parseXmpXml(xml));
          segments.push({ marker, start: segStart, end: segEnd, kind: 'xmp' });
        } else {
          addField(fields, 'APP1 block', `${segEnd - payloadStart} bytes`, 'Container & Other');
          segments.push({ marker, start: segStart, end: segEnd, kind: 'meta' });
        }
      } else if (marker === 0xed) { // APP13 IPTC / Photoshop
        addField(fields, 'IPTC / Photoshop block', `${segEnd - payloadStart} bytes`, 'IPTC Metadata');
        segments.push({ marker, start: segStart, end: segEnd, kind: 'iptc' });
      } else if (marker === 0xeb) { // APP11 JUMBF / C2PA
        const text = ascii(bytes, payloadStart, Math.min(64, segEnd - payloadStart));
        if (text.includes('c2pa') || text.includes('jumb')) {
          addField(fields, 'C2PA Content Credentials', `${segEnd - payloadStart} bytes`, 'Content Credentials (C2PA)');
        }
        segments.push({ marker, start: segStart, end: segEnd, kind: 'c2pa' });
      } else if (marker === 0xfe) { // COM
        const comment = cleanText(tdUtf8.decode(bytes.subarray(payloadStart, segEnd)));
        addField(fields, 'JPEG comment', comment || `${segEnd - payloadStart} bytes`, 'Author, Title & Software');
        segments.push({ marker, start: segStart, end: segEnd, kind: 'com' });
      } else if (marker === 0xec) { // APP12
        addField(fields, 'APP12 metadata', `${segEnd - payloadStart} bytes`, 'Container & Other');
        segments.push({ marker, start: segStart, end: segEnd, kind: 'meta' });
      } else {
        segments.push({ marker, start: segStart, end: segEnd, kind: 'keep' });
      }
      pos = segEnd;
    }

    return { segments, sosOffset, fields, orientation };
  }

  function buildOrientationApp1(orientation) {
    // Minimal 1-entry TIFF IFD0 carrying only Orientation (0x0112)
    return new Uint8Array([
      0xff, 0xe1, 0x00, 0x22,
      0x45, 0x78, 0x69, 0x66, 0x00, 0x00, // Exif\0\0
      0x4d, 0x4d, 0x00, 0x2a,             // MM *
      0x00, 0x00, 0x00, 0x08,             // IFD0 offset 8
      0x00, 0x01,                         // 1 entry
      0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, orientation & 0xff, 0x00, 0x00,
      0x00, 0x00, 0x00, 0x00              // Next IFD = 0
    ]);
  }

  function cleanJpegLossless(bytes) {
    const scan = scanJpeg(bytes);
    if (scan.sosOffset < 0) throw new Error('JPEG image scan (SOS) not found.');
    const dropKinds = new Set(['exif', 'xmp', 'iptc', 'c2pa', 'com', 'meta']);
    const chunks = [new Uint8Array([0xff, 0xd8])];
    let removedBlocks = 0;
    let orientationInjected = false;

    for (const seg of scan.segments) {
      if (dropKinds.has(seg.kind)) {
        removedBlocks++;
      } else {
        chunks.push(bytes.subarray(seg.start, seg.end));
        if (!orientationInjected && scan.orientation > 1 && scan.orientation <= 8 && seg.marker === 0xe0) {
          chunks.push(buildOrientationApp1(scan.orientation));
          orientationInjected = true;
        }
      }
    }
    if (!orientationInjected && scan.orientation > 1 && scan.orientation <= 8) {
      chunks.splice(1, 0, buildOrientationApp1(scan.orientation));
    }
    chunks.push(bytes.subarray(scan.sosOffset));

    const total = chunks.reduce((a, c) => a + c.length, 0);
    const out = new Uint8Array(total);
    let offset = 0;
    for (const c of chunks) {
      out.set(c, offset);
      offset += c.length;
    }
    return {
      bytes: out,
      removedBlocks,
      note: 'Lossless JPEG segment removal: stripped EXIF (including GPS & thumbnail), XMP, IPTC, C2PA and comments without re-encoding image pixels.' +
        (scan.orientation > 1 ? ' Photo orientation tag was kept so the picture stays upright.' : '')
    };
  }

  // ---------- PNG ----------
  async function inflateBytes(compressed) {
    if (typeof DecompressionStream === 'undefined') return null;
    try {
      const ds = new DecompressionStream('deflate');
      const writer = ds.writable.getWriter();
      writer.write(compressed);
      writer.close();
      const buf = await new Response(ds.readable).arrayBuffer();
      return new Uint8Array(buf);
    } catch (_) {
      return null;
    }
  }

  async function scanPng(bytes) {
    if (bytes.length < 8 || bytes[0] !== 0x89 || bytes[1] !== 0x50 || bytes[2] !== 0x4e || bytes[3] !== 0x47) {
      throw new Error('Invalid PNG signature.');
    }
    const chunks = [];
    const fields = [];
    let pos = 8;
    const STRIP_TYPES = new Set(['tEXt', 'zTXt', 'iTXt', 'eXIf', 'tIME', 'caBX']);

    while (pos + 12 <= bytes.length) {
      const len = u32be(bytes, pos);
      const type = ascii(bytes, pos + 4, 4);
      const dataStart = pos + 8;
      const chunkEnd = dataStart + len + 4;
      if (chunkEnd > bytes.length) throw new Error('Truncated PNG chunk.');
      const payload = bytes.subarray(dataStart, dataStart + len);

      if (type === 'tEXt') {
        const nul = payload.indexOf(0);
        const k = nul >= 0 ? tdLatin1.decode(payload.subarray(0, nul)) : 'Text';
        const v = nul >= 0 ? tdLatin1.decode(payload.subarray(nul + 1)) : tdLatin1.decode(payload);
        addField(fields, `PNG ${k}`, v);
      } else if (type === 'iTXt') {
        const nul = payload.indexOf(0);
        const k = nul >= 0 ? tdUtf8.decode(payload.subarray(0, nul)) : 'iTXt';
        let p = nul >= 0 ? nul + 1 : 0;
        const compFlag = payload[p++] || 0;
        p++; // compression method
        while (p < payload.length && payload[p] !== 0) p++; p++; // language tag
        while (p < payload.length && payload[p] !== 0) p++; p++; // translated keyword
        let rawText = payload.subarray(p);
        if (compFlag === 1) {
          const dec = await inflateBytes(rawText);
          if (dec) rawText = dec;
        }
        const text = tdUtf8.decode(rawText);
        if (k === 'XML:com.adobe.xmp') {
          addField(fields, 'XMP block', `${len} bytes`, 'XMP Metadata');
          fields.push(...parseXmpXml(text));
        } else {
          addField(fields, `PNG ${k}`, text);
        }
      } else if (type === 'zTXt') {
        const nul = payload.indexOf(0);
        const k = nul >= 0 ? tdLatin1.decode(payload.subarray(0, nul)) : 'Compressed text';
        const dec = nul >= 0 && nul + 2 < payload.length ? await inflateBytes(payload.subarray(nul + 2)) : null;
        addField(fields, `PNG ${k}`, dec ? tdLatin1.decode(dec) : `${len} compressed bytes`);
      } else if (type === 'eXIf') {
        addField(fields, 'EXIF block', `${len} bytes`, 'Camera & Capture');
        fields.push(...parseTiffExif(payload, 0, payload.length).fields);
      } else if (type === 'tIME' && len >= 7) {
        const y = u16be(payload, 0), mo = payload[2], d = payload[3], h = payload[4], mi = payload[5], s = payload[6];
        const pad = (n) => String(n).padStart(2, '0');
        addField(fields, 'PNG tIME', `${y}-${pad(mo)}-${pad(d)} ${pad(h)}:${pad(mi)}:${pad(s)} UTC`, 'Dates & Timestamps');
      } else if (type === 'caBX') {
        addField(fields, 'C2PA Content Credentials', `${len} bytes`, 'Content Credentials (C2PA)');
      }

      chunks.push({ type, start: pos, end: chunkEnd, strip: STRIP_TYPES.has(type) });
      pos = chunkEnd;
      if (type === 'IEND') break;
    }

    return { chunks, trailingStart: pos, fields };
  }

  async function cleanPngLossless(bytes) {
    const scan = await scanPng(bytes);
    const parts = [bytes.subarray(0, 8)];
    let removedBlocks = 0;
    for (const c of scan.chunks) {
      if (c.strip) removedBlocks++;
      else parts.push(bytes.subarray(c.start, c.end));
    }
    const total = parts.reduce((a, p) => a + p.length, 0);
    const out = new Uint8Array(total);
    let off = 0;
    for (const p of parts) { out.set(p, off); off += p.length; }
    return {
      bytes: out,
      removedBlocks,
      note: 'Lossless PNG chunk removal: stripped text chunks (AI prompts & parameters), XMP, eXIf, tIME and C2PA while preserving encoded pixels and transparency.'
    };
  }

  // ---------- WEBP ----------
  function scanWebp(bytes) {
    if (bytes.length < 12 || ascii(bytes, 0, 4) !== 'RIFF' || ascii(bytes, 8, 4) !== 'WEBP') {
      throw new Error('Invalid WebP header.');
    }
    const chunks = [];
    const fields = [];
    let pos = 12;
    const STRIP = new Set(['EXIF', 'XMP ', 'C2PA']);
    while (pos + 8 <= bytes.length) {
      const id = ascii(bytes, pos, 4);
      const size = u32le(bytes, pos + 4);
      const padded = size + (size & 1);
      const end = pos + 8 + padded;
      if (end > bytes.length) throw new Error('Truncated WebP chunk.');
      const payload = bytes.subarray(pos + 8, pos + 8 + size);
      if (id === 'EXIF') {
        addField(fields, 'EXIF block', `${size} bytes`, 'Camera & Capture');
        const exOff = ascii(payload, 0, 6) === 'Exif\0\0' ? 6 : 0;
        fields.push(...parseTiffExif(payload, exOff, payload.length - exOff).fields);
      } else if (id === 'XMP ') {
        addField(fields, 'XMP block', `${size} bytes`, 'XMP Metadata');
        fields.push(...parseXmpXml(tdUtf8.decode(payload)));
      } else if (id === 'C2PA') {
        addField(fields, 'C2PA Content Credentials', `${size} bytes`, 'Content Credentials (C2PA)');
      }
      chunks.push({ id, start: pos, end, strip: STRIP.has(id) });
      pos = end;
    }
    return { chunks, fields };
  }

  function cleanWebpLossless(bytes) {
    const scan = scanWebp(bytes);
    const parts = [new Uint8Array(bytes.subarray(0, 12))];
    let removedBlocks = 0;
    for (const c of scan.chunks) {
      if (c.strip) {
        removedBlocks++;
      } else {
        const slice = new Uint8Array(bytes.subarray(c.start, c.end));
        if (c.id === 'VP8X' && slice.length >= 9) {
          slice[8] &= ~(0x08 | 0x04); // clear EXIF + XMP flags
        }
        parts.push(slice);
      }
    }
    const total = parts.reduce((a, p) => a + p.length, 0);
    const out = new Uint8Array(total);
    let off = 0;
    for (const p of parts) { out.set(p, off); off += p.length; }
    const riffSize = total - 8;
    out[4] = riffSize & 0xff;
    out[5] = (riffSize >> 8) & 0xff;
    out[6] = (riffSize >> 16) & 0xff;
    out[7] = (riffSize >> 24) & 0xff;
    return {
      bytes: out,
      removedBlocks,
      note: 'Lossless WebP chunk removal: stripped EXIF, XMP and C2PA chunks without re-encoding pixels.'
    };
  }

  // ---------- MP3 (ID3v2 + ID3v1) ----------
  const ID3_FRAMES = {
    TIT2: 'Title', TT2: 'Title',
    TPE1: 'Artist', TP1: 'Artist',
    TALB: 'Album', TAL: 'Album',
    TPE2: 'Album artist',
    TYER: 'Year', TDRC: 'Date', TYE: 'Year',
    TCON: 'Genre', TCO: 'Genre',
    COMM: 'Comment', COM: 'Comment',
    TENC: 'Encoded by',
    TSSE: 'Encoder settings',
    TCOP: 'Copyright',
    TPUB: 'Publisher',
    TCOM: 'Composer',
    APIC: 'Embedded cover art'
  };

  function decodeId3Text(payload, isComment) {
    if (!payload.length) return '';
    const enc = payload[0];
    let start = 1;
    if (isComment) {
      if (payload.length < 5) return '';
      start = 4; // lang
      if (enc === 0 || enc === 3) {
        while (start < payload.length && payload[start] !== 0) start++;
        start++;
      } else {
        while (start + 1 < payload.length && !(payload[start] === 0 && payload[start + 1] === 0)) start += 2;
        start += 2;
      }
    }
    if (start >= payload.length) return '';
    const raw = payload.subarray(start);
    if (enc === 0) return cleanText(tdLatin1.decode(raw));
    if (enc === 3) return cleanText(tdUtf8.decode(raw));
    if (enc === 1 || enc === 2) {
      if (raw.length >= 2 && raw[0] === 0xfe && raw[1] === 0xff) return cleanText(tdUtf16Be.decode(raw.subarray(2)));
      if (raw.length >= 2 && raw[0] === 0xff && raw[1] === 0xfe) return cleanText(tdUtf16Le.decode(raw.subarray(2)));
      return cleanText((enc === 2 ? tdUtf16Be : tdUtf16Le).decode(raw));
    }
    return '';
  }

  function scanMp3(bytes) {
    const fields = [];
    let audioStart = 0;
    let hasId3v2 = false;
    if (bytes.length >= 10 && ascii(bytes, 0, 3) === 'ID3') {
      const version = bytes[3];
      if (version >= 2 && version <= 4 && (bytes[6] & 0x80) === 0 && (bytes[7] & 0x80) === 0 && (bytes[8] & 0x80) === 0 && (bytes[9] & 0x80) === 0) {
        hasId3v2 = true;
        const size = ((bytes[6] & 0x7f) << 21) | ((bytes[7] & 0x7f) << 14) | ((bytes[8] & 0x7f) << 7) | (bytes[9] & 0x7f);
        const bodyEnd = Math.min(bytes.length, 10 + size);
        const footer = version === 4 && (bytes[5] & 0x10) !== 0 ? 10 : 0;
        audioStart = Math.min(bytes.length, bodyEnd + footer);
        const isV22 = version === 2;
        let p = 10;
        const hdrLen = isV22 ? 6 : 10;
        while (p + hdrLen <= bodyEnd) {
          if (bytes[p] === 0) break;
          const id = ascii(bytes, p, isV22 ? 3 : 4);
          if (!/^[A-Z0-9]{3,4}$/.test(id)) break;
          let frameSize;
          if (isV22) {
            frameSize = (bytes[p + 3] << 16) | (bytes[p + 4] << 8) | bytes[p + 5];
          } else if (version === 4) {
            frameSize = ((bytes[p + 4] & 0x7f) << 21) | ((bytes[p + 5] & 0x7f) << 14) | ((bytes[p + 6] & 0x7f) << 7) | (bytes[p + 7] & 0x7f);
          } else {
            frameSize = u32be(bytes, p + 4);
          }
          if (frameSize <= 0 || p + hdrLen + frameSize > bodyEnd) break;
          const payload = bytes.subarray(p + hdrLen, p + hdrLen + frameSize);
          const label = ID3_FRAMES[id] || (id.startsWith('T') ? `ID3 ${id}` : null);
          if (id === 'APIC' || id === 'PIC') {
            addField(fields, 'Embedded cover art', `${frameSize} bytes`);
          } else if (label) {
            const val = decodeId3Text(payload, id === 'COMM' || id === 'COM');
            if (val) addField(fields, label, val);
          }
          p += hdrLen + frameSize;
        }
      }
    }
    let audioEnd = bytes.length;
    let hasId3v1 = false;
    if (bytes.length - audioStart >= 128 && ascii(bytes, bytes.length - 128, 3) === 'TAG') {
      hasId3v1 = true;
      audioEnd = bytes.length - 128;
      const base = audioEnd;
      const v1 = [
        ['Title', base + 3, 30],
        ['Artist', base + 33, 30],
        ['Album', base + 63, 30],
        ['Year', base + 93, 4],
        ['Comment', base + 97, 30]
      ];
      for (const [k, off, len] of v1) {
        const val = cleanText(tdLatin1.decode(bytes.subarray(off, off + len)));
        if (val && !fields.some((f) => f.key === k)) addField(fields, `${k} (ID3v1)`, val);
      }
    }
    return { audioStart, audioEnd, hasId3v2, hasId3v1, fields };
  }

  function cleanMp3Lossless(bytes) {
    const scan = scanMp3(bytes);
    const out = bytes.subarray(scan.audioStart, scan.audioEnd);
    const removedBlocks = (scan.hasId3v2 ? 1 : 0) + (scan.hasId3v1 ? 1 : 0);
    return {
      bytes: new Uint8Array(out),
      removedBlocks,
      note: 'Lossless MP3 ID3v1/ID3v2 removal: MPEG audio bytes are preserved unchanged. Non-ID3 APE tags (if any) are not covered.'
    };
  }

  // ---------- MP4 / MOV (Inspect only) ----------
  const MP4_ATOM_LABELS = {
    '\u00a9nam': 'Title',
    '\u00a9ART': 'Artist',
    '\u00a9alb': 'Album',
    'aART': 'Album artist',
    '\u00a9day': 'Year / Date',
    '\u00a9too': 'Encoder / Software',
    '\u00a9cmt': 'Comment',
    '\u00a9wrt': 'Composer',
    '\u00a9gen': 'Genre',
    '\u00a9xyz': 'GPS coordinates',
    'cprt': 'Copyright'
  };

  function scanMp4(bytes) {
    const fields = [];
    const containerBoxes = new Set(['moov', 'udta', 'meta', 'ilst', 'trak']);
    function walk(start, end) {
      let p = start;
      while (p + 8 <= end) {
        let size = u32be(bytes, p);
        const type = ascii(bytes, p + 4, 4);
        let header = 8;
        if (size === 1 && p + 16 <= end) {
          size = u32be(bytes, p + 12); // lower 32 bits bounded by buffer
          header = 16;
        } else if (size === 0) {
          size = end - p;
        }
        if (size < header || p + size > end) break;
        const payloadStart = p + header;
        const boxEnd = p + size;

        if (type === 'ftyp' && size >= 12) {
          addField(fields, 'Major brand', ascii(bytes, payloadStart, 4), 'Container & Other');
        } else if (type === 'mvhd' && size >= 20) {
          const version = bytes[payloadStart];
          const ctime = version === 0 ? u32be(bytes, payloadStart + 4) : 0;
          if (ctime > 2082844800) {
            const d = new Date((ctime - 2082844800) * 1000);
            if (!isNaN(d.getTime())) addField(fields, 'Creation time', d.toISOString(), 'Dates & Timestamps');
          }
        } else if (MP4_ATOM_LABELS[type]) {
          // Look for inner 'data' atom
          let dp = payloadStart;
          while (dp + 16 <= boxEnd) {
            const ds = u32be(bytes, dp);
            const dt = ascii(bytes, dp + 4, 4);
            if (ds < 8 || dp + ds > boxEnd) break;
            if (dt === 'data' && ds > 16) {
              const txt = cleanText(tdUtf8.decode(bytes.subarray(dp + 16, dp + ds)));
              if (txt) addField(fields, MP4_ATOM_LABELS[type], txt);
            }
            dp += ds;
          }
        } else if (containerBoxes.has(type)) {
          const innerStart = type === 'meta' ? payloadStart + 4 : payloadStart;
          if (innerStart < boxEnd) walk(innerStart, boxEnd);
        }
        p = boxEnd;
      }
    }
    walk(0, bytes.length);
    return fields;
  }

  // ---------- PDF (Inspect only) ----------
  function scanPdf(bytes) {
    const fields = [];
    const text = tdLatin1.decode(bytes.subarray(0, Math.min(bytes.length, 4 * 1024 * 1024)));
    if (/\/Encrypt\b/.test(text)) addField(fields, 'Encryption', 'PDF is encrypted', 'Container & Other');
    if (/\/Type\s*\/Sig\b/.test(text) || /\/ByteRange\s*\[/.test(text)) {
      addField(fields, 'Digital signature', 'Signed PDF detected', 'Container & Other');
    }
    const keys = ['Title', 'Author', 'Subject', 'Keywords', 'Creator', 'Producer', 'CreationDate', 'ModDate'];
    for (const key of keys) {
      const re = new RegExp(`\\/${key}\\s*\\(([^)]{1,400})\\)`, 'g');
      const m = re.exec(text);
      if (m) {
        const val = m[1].replace(/\\([()\\])/g, '$1');
        addField(fields, key, val);
      }
    }
    const xmpMatch = text.match(/<x:xmpmeta[\s\S]{0,65536}?<\/x:xmpmeta>/i);
    if (xmpMatch) {
      addField(fields, 'Document XMP', 'Embedded XML metadata present', 'XMP Metadata');
      fields.push(...parseXmpXml(xmpMatch[0], 'XMP · '));
    }
    return fields;
  }

  // ---------- Office OOXML (Inspect only) ----------
  async function scanOffice(bytes) {
    const fields = [];
    let p = 0;
    while (p + 30 <= bytes.length) {
      if (bytes[p] !== 0x50 || bytes[p + 1] !== 0x4b || bytes[p + 2] !== 0x03 || bytes[p + 3] !== 0x04) break;
      const method = u16le(bytes, p + 8);
      const compSize = u32le(bytes, p + 18);
      const nameLen = u16le(bytes, p + 26);
      const extraLen = u16le(bytes, p + 28);
      const nameStart = p + 30;
      const dataStart = nameStart + nameLen + extraLen;
      if (dataStart > bytes.length) break;
      const entryName = tdUtf8.decode(bytes.subarray(nameStart, nameStart + nameLen));
      if (compSize === 0xffffffff || dataStart + compSize > bytes.length) break;
      const payload = bytes.subarray(dataStart, dataStart + compSize);

      if (entryName === 'docProps/core.xml' || entryName === 'docProps/app.xml') {
        let raw = payload;
        if (method === 8 && typeof DecompressionStream !== 'undefined') {
          try {
            const ds = new DecompressionStream('deflate-raw');
            const w = ds.writable.getWriter();
            w.write(payload);
            w.close();
            raw = new Uint8Array(await new Response(ds.readable).arrayBuffer());
          } catch (_) {
            raw = null;
          }
        } else if (method !== 0) {
          raw = null;
        }
        if (raw) {
          const xml = tdUtf8.decode(raw);
          const tags = entryName === 'docProps/core.xml'
            ? [['dc:creator', 'Author'], ['cp:lastModifiedBy', 'Last modified by'], ['dc:title', 'Title'],
               ['dc:subject', 'Subject'], ['cp:keywords', 'Keywords'], ['dc:description', 'Description'],
               ['dcterms:created', 'Created'], ['dcterms:modified', 'Modified']]
            : [['Application', 'Application'], ['AppVersion', 'AppVersion'], ['Company', 'Company'], ['Manager', 'Manager']];
          for (const [tag, label] of tags) {
            const esc = tag.replace(':', '\\:');
            const m = xml.match(new RegExp(`<${esc}[^>]*>([\\s\\S]*?)<\\/${esc}>`, 'i'));
            if (m && cleanText(m[1])) addField(fields, label, cleanText(m[1]));
          }
        }
      }
      p = dataStart + compSize;
    }
    return fields;
  }

  async function inspectBytes(bytes, name, mime) {
    const kind = detectKind(name, mime, bytes);
    let fields = [];
    let note = '';
    if (kind === 'jpeg') {
      fields = scanJpeg(bytes).fields;
      note = 'Lossless segment cleaning supported in browser.';
    } else if (kind === 'png') {
      fields = (await scanPng(bytes)).fields;
      note = 'Lossless chunk cleaning supported in browser.';
    } else if (kind === 'webp') {
      fields = scanWebp(bytes).fields;
      note = 'Lossless RIFF chunk cleaning supported in browser.';
    } else if (kind === 'mp3') {
      fields = scanMp3(bytes).fields;
      note = 'Lossless ID3v1/ID3v2 cleaning supported in browser.';
    } else if (kind === 'mp4') {
      fields = scanMp4(bytes);
      note = 'Inspect-only in browser. Use the MetaVault Android app for verified MP4 stream-copy editing and removal.';
    } else if (kind === 'pdf') {
      fields = scanPdf(bytes);
      note = 'Inspect-only in browser. Use the MetaVault Android app for verified PDF Info & XMP cleaning.';
    } else if (kind === 'office') {
      fields = await scanOffice(bytes);
      note = 'Inspect-only in browser. Use the MetaVault Android app for verified Office property editing & cleaning.';
    } else {
      note = 'Unsupported format for browser inspection.';
    }
    return {
      kind,
      canCleanLossless: ['jpeg', 'png', 'webp', 'mp3'].includes(kind),
      canConvertImage: ['jpeg', 'png', 'webp'].includes(kind),
      fields,
      sensitiveCount: fields.filter((f) => f.sensitive).length,
      note
    };
  }

  async function cleanLosslessBytes(bytes, name, mime) {
    const kind = detectKind(name, mime, bytes);
    if (kind === 'jpeg') return cleanJpegLossless(bytes);
    if (kind === 'png') return await cleanPngLossless(bytes);
    if (kind === 'webp') return cleanWebpLossless(bytes);
    if (kind === 'mp3') return cleanMp3Lossless(bytes);
    throw new Error('Lossless browser cleaning supports JPG, PNG, WEBP and MP3 only.');
  }

  return {
    detectKind,
    inspectBytes,
    cleanLosslessBytes,
    parseTiffExif,
    scanJpeg,
    cleanJpegLossless,
    scanPng,
    cleanPngLossless,
    scanWebp,
    cleanWebpLossless,
    scanMp3,
    cleanMp3Lossless,
    scanMp4,
    scanPdf,
    scanOffice
  };
});
