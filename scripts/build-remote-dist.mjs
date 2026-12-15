#!/usr/bin/env node
// Incrementally build the nginx static delivery directory (dist/) from Library/.
// Usage: node scripts/build-remote-dist.mjs [--library Library] [--out dist] [--name LocalMusic] [--force] [--concurrency 4]

import { createHash } from 'node:crypto'
import { createReadStream, createWriteStream, promises as fs } from 'node:fs'
import { spawn } from 'node:child_process'
import { pipeline } from 'node:stream/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const options = parseArgs(process.argv.slice(2))
const libraryDir = path.resolve(ROOT, options.library ?? 'Library')
const outDir = path.resolve(ROOT, options.out ?? 'dist')
const indexName = options.name ?? 'LocalMusic'
const force = options.force === true
const concurrency = Math.max(1, Math.min(16, Number(options.concurrency ?? 4) || 4))
const ffprobeBin = process.env.FFPROBE || 'ffprobe'
const ffmpegBin = process.env.FFMPEG || 'ffmpeg'
const MANIFEST_NAME = '.manifest.json'

const MIME_BY_EXT = {
  '.mp3': 'audio/mpeg',
  '.m4a': 'audio/mp4',
  '.aac': 'audio/aac',
  '.flac': 'audio/flac',
  '.wav': 'audio/wav',
  '.ogg': 'audio/ogg',
  '.opus': 'audio/ogg',
}

function parseArgs(argv) {
  const result = {}
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === '--force') result.force = true
    else if (arg.startsWith('--')) {
      const key = arg.slice(2)
      const value = argv[++i]
      if (value === undefined) throw new Error(`缺少参数值: ${arg}`)
      result[key] = value
    } else {
      throw new Error(`未知参数: ${arg}`)
    }
  }
  return result
}

function sha256(text) {
  return createHash('sha256').update(text).digest('hex')
}

function normalizeRelative(file) {
  return file.split(path.sep).join('/')
}

function safeRelative(file) {
  if (typeof file !== 'string' || !/^(audio|covers|lyrics)\/[a-f0-9]{16}\.(mp3|m4a|aac|flac|wav|ogg|opus|jpg|lrc)$/.test(file)) {
    throw new Error(`非法的输出路径: ${file}`)
  }
  return file
}

async function pathExists(file) {
  try {
    await fs.access(file)
    return true
  } catch {
    return false
  }
}

async function writeAtomic(target, data) {
  const temp = `${target}.tmp-${process.pid}`
  await fs.writeFile(temp, data)
  await replaceFile(temp, target)
}

async function replaceFile(temp, target) {
  try {
    await fs.rename(temp, target)
  } catch {
    await fs.rm(target, { force: true })
    await fs.rename(temp, target)
  }
}

async function sha256File(file) {
  const hash = createHash('sha256')
  for await (const chunk of createReadStream(file)) hash.update(chunk)
  return hash.digest('hex')
}

async function copyWithHash(source, target) {
  const temp = `${target}.tmp-${process.pid}`
  const hash = createHash('sha256')
  const input = createReadStream(source)
  input.on('data', (chunk) => hash.update(chunk))
  try {
    await pipeline(input, createWriteStream(temp))
    await replaceFile(temp, target)
  } catch (error) {
    await fs.rm(temp, { force: true })
    throw error
  }
  const stat = await fs.stat(target)
  return { size: stat.size, sha256: hash.digest('hex') }
}

function runCapture(command, args, label) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { windowsHide: true })
    const stdout = []
    const stderr = []
    child.stdout.on('data', (chunk) => stdout.push(chunk))
    child.stderr.on('data', (chunk) => stderr.push(chunk))
    child.on('error', (error) => {
      reject(new Error(`${label || command} 无法执行: ${error.message}`))
    })
    child.on('close', (code) => {
      if (code !== 0) {
        const detail = Buffer.concat(stderr).toString('utf8').trim()
        reject(new Error(`${label || command} 失败 (exit ${code})${detail ? `: ${detail}` : ''}`))
      } else {
        resolve(Buffer.concat(stdout).toString('utf8'))
      }
    })
  })
}

async function checkTool(command, args, label) {
  try {
    await runCapture(command, args, label)
  } catch (error) {
    throw new Error(`未找到可用的 ${label}，请安装 FFmpeg 并加入 PATH（${error.message}）`)
  }
}

async function walkLibrary(dir, current, found) {
  let entries
  try {
    entries = await fs.readdir(current, { withFileTypes: true })
  } catch (error) {
    if (current === dir && error.code === 'ENOENT') throw new Error(`音乐目录不存在: ${dir}`)
    throw error
  }
  for (const entry of entries) {
    if (entry.name.startsWith('.')) continue
    const full = path.join(current, entry.name)
    if (entry.isDirectory()) await walkLibrary(dir, full, found)
    else if (entry.isFile()) {
      const ext = path.extname(entry.name).toLowerCase()
      if (MIME_BY_EXT[ext]) {
        const stat = await fs.stat(full)
        found.push({ full, relative: normalizeRelative(path.relative(dir, full)), ext, size: stat.size, mtimeMs: Math.round(stat.mtimeMs) })
      }
    }
  }
}

async function outputFilesExist(entry) {
  if (!entry) return false
  for (const key of ['audio', 'cover', 'lyrics']) {
    const file = entry[key]
    if (!file) continue
    const relative = safeRelative(file.path)
    try {
      const stat = await fs.stat(path.join(outDir, relative))
      if (stat.size !== file.size) return false
    } catch {
      return false
    }
  }
  return true
}

async function removeTrackFiles(entry) {
  if (!entry) return
  for (const key of ['audio', 'cover', 'lyrics']) {
    const file = entry[key]
    if (!file?.path) continue
    try { await fs.rm(path.join(outDir, safeRelative(file.path)), { force: true }) } catch { /* ignore */ }
  }
}

function tagValue(tags, key) {
  for (const [name, value] of Object.entries(tags || {})) {
    if (name.toLowerCase() === key) {
      const text = String(value ?? '').trim()
      if (text) return text
    }
  }
  return ''
}

function extractLyrics(tags) {
  const normalized = Object.entries(tags || {}).map(([key, value]) => [key.toLowerCase(), String(value ?? '')])
  const exact = normalized.find(([key, value]) => key === 'lyrics' && value.trim())
  const candidate = exact || normalized.find(([key, value]) => (key.startsWith('lyrics-') || key.startsWith('lyrics_') || key === 'syncedlyrics' || key === 'unsyncedlyrics') && value.trim())
  return candidate ? candidate[1].replace(/\r\n?/g, '\n').trim() : ''
}

async function probe(source) {
  let json
  try {
    const output = await runCapture(ffprobeBin, [
      '-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', source,
    ], 'ffprobe')
    json = JSON.parse(output)
  } catch {
    return null
  }
  const format = json.format || {}
  const streams = Array.isArray(json.streams) ? json.streams : []
  const tags = format.tags || {}
  const duration = Number.parseFloat(format.duration)
  return {
    durationMs: Number.isFinite(duration) && duration > 0 ? Math.round(duration * 1000) : 0,
    title: tagValue(tags, 'title'),
    artist: tagValue(tags, 'artist'),
    album: tagValue(tags, 'album'),
    lyrics: extractLyrics(tags),
    hasVideo: streams.some((stream) => stream?.codec_type === 'video'),
  }
}

async function extractCover(source, target) {
  const temp = `${target}.tmp-${process.pid}.jpg`
  try {
    await runCapture(ffmpegBin, [
      '-hide_banner', '-loglevel', 'error', '-y', '-i', source,
      '-map', '0:v:0', '-frames:v', '1',
      '-vf', "scale='min(512,iw)':-2:flags=lanczos",
      '-q:v', '3', '-f', 'mjpeg', temp,
    ], 'ffmpeg')
    const stat = await fs.stat(temp)
    if (stat.size <= 0) throw new Error('empty cover')
    await replaceFile(temp, target)
    return { size: stat.size, sha256: await sha256File(target) }
  } catch {
    await fs.rm(temp, { force: true })
    return null
  }
}

function baseName(relative) {
  const file = path.basename(relative)
  return file.slice(0, Math.max(0, file.length - path.extname(file).length)) || file
}

async function buildTrack(file) {
  const id = sha256(file.relative).slice(0, 16)
  const stem = baseName(file.relative)
  const audioRelative = safeRelative(`audio/${id}${file.ext}`)
  const audioTarget = path.join(outDir, audioRelative)
  let audio
  try {
    audio = await copyWithHash(file.full, audioTarget)
  } catch (error) {
    throw new Error(`复制音频失败 ${file.relative}: ${error.message}`)
  }

  const meta = await probe(file.full)
  const title = meta?.title || stem
  const artist = meta?.artist || '未知歌手'
  const album = meta?.album || '未知专辑'
  const durationMs = meta?.durationMs || 0

  let cover = null
  const coverRelative = safeRelative(`covers/${id}.jpg`)
  const coverTarget = path.join(outDir, coverRelative)
  if (meta?.hasVideo) {
    const result = await extractCover(file.full, coverTarget)
    if (result) cover = { path: coverRelative, ...result }
  }
  if (!cover) await fs.rm(coverTarget, { force: true })

  let lyrics = null
  const lyricsRelative = safeRelative(`lyrics/${id}.lrc`)
  const lyricsTarget = path.join(outDir, lyricsRelative)
  const lyricsText = meta?.lyrics || ''
  if (lyricsText) {
    const data = Buffer.from(lyricsText, 'utf8')
    await writeAtomic(lyricsTarget, data)
    lyrics = { path: lyricsRelative, size: data.length, sha256: sha256(data) }
  } else {
    await fs.rm(lyricsTarget, { force: true })
  }

  return {
    id,
    relative: file.relative,
    mime: MIME_BY_EXT[file.ext],
    durationMs,
    title,
    artist,
    album,
    sourceSize: file.size,
    sourceMtimeMs: file.mtimeMs,
    sourceSha256: audio.sha256,
    updatedAt: file.mtimeMs,
    audio: { path: audioRelative, ...audio },
    cover,
    lyrics,
  }
}

async function main() {
  await checkTool(ffprobeBin, ['-version'], 'ffprobe')
  await checkTool(ffmpegBin, ['-version'], 'ffmpeg')

  for (const name of ['audio', 'covers', 'lyrics']) {
    await fs.mkdir(path.join(outDir, name), { recursive: true })
  }

  const manifestPath = path.join(outDir, MANIFEST_NAME)
  let previous = { version: 1, name: indexName, indexUpdatedAt: 0, tracks: {}, distFiles: {} }
  let manifestExists = false
  try {
    const parsed = JSON.parse(await fs.readFile(manifestPath, 'utf8'))
    if (parsed && parsed.version === 1 && parsed.tracks && typeof parsed.tracks === 'object') {
      previous = parsed
      manifestExists = true
    }
  } catch { /* First build or corrupt manifest: rebuild files as needed. */ }

  const files = []
  await walkLibrary(libraryDir, libraryDir, files)
  files.sort((a, b) => a.relative.localeCompare(b.relative, 'en'))

  const seenIds = new Map()
  const tracks = {}
  let changedTracks = 0
  let unchangedTracks = 0
  let added = 0
  let updated = 0
  let metadataFailures = 0
  let processed = 0

  const queue = files.slice()
  let cursor = 0
  const oldTracks = previous.tracks || {}

  async function worker() {
    while (true) {
      const index = cursor++
      if (index >= queue.length) return
      const file = queue[index]
      const id = sha256(file.relative).slice(0, 16)
      if (seenIds.has(id)) throw new Error(`曲目 ID 冲突: ${seenIds.get(id)} / ${file.relative}`)
      seenIds.set(id, file.relative)

      const old = oldTracks[file.relative]
      const sameSource = old && old.sourceSize === file.size && old.sourceMtimeMs === file.mtimeMs && old.mime === MIME_BY_EXT[file.ext]
      if (!force && sameSource && await outputFilesExist(old)) {
        tracks[file.relative] = { ...old, id }
        unchangedTracks++
        continue
      }

      if (old) await removeTrackFiles(old)
      const entry = await buildTrack(file)
      const probeMeta = entry
      if (probeMeta.durationMs === 0 && probeMeta.title === baseName(file.relative)) metadataFailures++
      tracks[file.relative] = entry
      changedTracks++
      if (old) updated++
      else added++
      processed++
      if (processed % 25 === 0) {
        console.log(`已处理 ${processed} 首（新增 ${added}，更新 ${updated}）`)
      }
    }
  }

  await Promise.all(Array.from({ length: Math.min(concurrency, queue.length || 1) }, () => worker()))

  let removed = 0
  for (const relative of Object.keys(oldTracks)) {
    if (tracks[relative]) continue
    await removeTrackFiles(oldTracks[relative])
    removed++
  }

  const sortedTracks = {}
  for (const relative of Object.keys(tracks).sort((a, b) => a.localeCompare(b, 'en'))) {
    sortedTracks[relative] = tracks[relative]
  }

  const distFiles = {}
  for (const entry of Object.values(sortedTracks)) {
    for (const key of ['audio', 'cover', 'lyrics']) {
      const file = entry[key]
      if (!file) continue
      distFiles[safeRelative(file.path)] = { size: file.size, sha256: file.sha256 }
    }
  }

  const indexChanged = changedTracks > 0 || removed > 0 || previous.name !== indexName || !manifestExists || previous.indexUpdatedAt === 0
  let indexUpdatedAt = previous.indexUpdatedAt || Date.now()
  if (indexChanged) {
    indexUpdatedAt = Date.now()
    const index = {
      version: 1,
      name: indexName,
      updatedAt: indexUpdatedAt,
      tracks: Object.values(sortedTracks).map((entry) => {
        const track = {
          id: entry.id,
          title: entry.title,
          artist: entry.artist,
          album: entry.album,
          durationMs: entry.durationMs,
          mime: entry.mime,
          size: entry.audio.size,
          url: entry.audio.path,
        }
        if (entry.cover) track.coverUrl = entry.cover.path
        if (entry.lyrics) track.lyricsUrl = entry.lyrics.path
        track.updatedAt = entry.updatedAt
        return track
      }),
    }
    const data = Buffer.from(JSON.stringify(index, null, 2) + '\n', 'utf8')
    await writeAtomic(path.join(outDir, 'index.json'), data)
    distFiles['index.json'] = { size: data.length, sha256: sha256(data) }
  } else {
    const indexFile = path.join(outDir, 'index.json')
    const existing = previous.distFiles?.['index.json']
    const stat = await fs.stat(indexFile).catch(() => null)
    if (existing && stat && stat.size === existing.size) {
      distFiles['index.json'] = existing
    } else {
      // Rebuild the index without bumping updatedAt if only the index file was missing.
      const index = {
        version: 1,
        name: indexName,
        updatedAt: indexUpdatedAt,
        tracks: Object.values(sortedTracks).map((entry) => {
          const track = {
            id: entry.id,
            title: entry.title,
            artist: entry.artist,
            album: entry.album,
            durationMs: entry.durationMs,
            mime: entry.mime,
            size: entry.audio.size,
            url: entry.audio.path,
          }
          if (entry.cover) track.coverUrl = entry.cover.path
          if (entry.lyrics) track.lyricsUrl = entry.lyrics.path
          track.updatedAt = entry.updatedAt
          return track
        }),
      }
      const data = Buffer.from(JSON.stringify(index, null, 2) + '\n', 'utf8')
      await writeAtomic(indexFile, data)
      distFiles['index.json'] = { size: data.length, sha256: sha256(data) }
    }
  }

  const sortedDistFiles = {}
  for (const relative of Object.keys(distFiles).sort((a, b) => a.localeCompare(b, 'en'))) {
    sortedDistFiles[relative] = distFiles[relative]
  }

  const manifest = {
    version: 1,
    name: indexName,
    indexUpdatedAt,
    tracks: sortedTracks,
    distFiles: sortedDistFiles,
  }
  await writeAtomic(manifestPath, Buffer.from(JSON.stringify(manifest), 'utf8'))

  console.log(`生成完成: ${Object.keys(sortedTracks).length} 首曲目 -> ${path.relative(ROOT, outDir) || outDir}`)
  console.log(`新增 ${added}，更新 ${updated}，移除 ${removed}，未变化 ${unchangedTracks}${metadataFailures ? `，元数据读取失败 ${metadataFailures}` : ''}`)
  if (changedTracks === 0 && removed === 0 && !indexChanged) console.log('dist 已是最新，无需重新生成。')
}

main().catch((error) => {
  console.error(`错误: ${error.message}`)
  process.exit(1)
})