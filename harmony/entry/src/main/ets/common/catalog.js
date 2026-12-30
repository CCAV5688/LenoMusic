// Adapter for the variable JSON formats used by the five providers.
import http from '@ohos.net.http'

const NET = 'https://music.163.com/'
const KW = 'https://www.kuwo.cn/'
const INDEX = 'https://yinyueku.cn/api.php'
const enc = encodeURIComponent
const sources = ['网易云','酷我','QQ音乐','酷狗','音乐库']
const clean = value => String(value || '').replace(/<[^>]+>/g, '').replace(/&amp;/g, '&').replace(/&#39;/g, "'").trim()
const norm = s => clean(s).normalize('NFKC').toLowerCase().replace(/\s+/g, '').replace(/’/g, "'")
const credits = s => clean(s).split(/\s+(?:feat\.?|ft\.?)\s+|[、/&,，;；]/i).map(norm).filter(Boolean).sort().join('|')
const artists = a => Array.isArray(a) ? a.map(x => clean(x.name || x)).join(' / ') : clean(a)
const secure = s => String(s || '').replace(/^http:/, 'https:')
const unique = list => {
  const seen = new Set()
  return list.filter(s => s.name && s.id && !seen.has(s.key) && seen.add(s.key))
}
function track(source, id, title, artist, seconds, cover, provider = '', signature = '') {
  return {source, id:String(id || ''), key:source + '-' + provider + '-' + id, name:clean(title), artist:artists(artist),
    seconds:Math.floor(Number(seconds) || 0), cover:secure(cover), provider, signature}
}
function imported(name, artist, sec) {
  return track('导入',norm(name)+'|'+norm(artists(artist)),name,artist,sec,'')
}
export function matches(a,b) {
  return norm(a.name) === norm(b.name) && (!a.seconds || !b.seconds || Math.abs(a.seconds-b.seconds) <= 6) &&
    (a.artist ? a.artist !== '未知歌手' && credits(a.artist) === credits(b.artist) : a.source === '导入')
}

async function fetchText(url, body, asJson = false) {
  const client = http.createHttp()
  try {
    const headers = {'User-Agent':'Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/134.0.0.0 Mobile Safari/537.36'}
    if (url.startsWith(NET)) headers.Referer = NET
    if (/^https:\/\/[cu]\.y\.qq\.com\//.test(url)) headers.Referer = 'https://y.qq.com/'
    const options = {method:http.RequestMethod.GET, header:headers, connectTimeout:4000, readTimeout:6000,
      expectDataType:http.HttpDataType.STRING, usingCache:false, maxLimit:8388608}
    if (body) {
      options.method = http.RequestMethod.POST
      headers['Content-Type'] = asJson ? 'application/json' : 'application/x-www-form-urlencoded'
      options.extraData = asJson ? JSON.stringify(body) : body
    }
    const resp = await client.request(url, options)
    if (resp.responseCode !== 200 || !resp.result) throw Error('音源没有响应')
    return resp.result
  } finally { client.destroy() }
}
const get = async url => JSON.parse(await fetchText(url))
async function qq(module, method, param) {
  const search = method.startsWith('DoSearch')
  const k = search ? module+'.'+method : 'req'
  const body = {comm:{ct:search ? 11 : 19,cv:13020508,v:13020508,format:'json',tmeAppID:'qqmusic'}}
  body[k] = {module,method,param}
  return JSON.parse(await fetchText('https://u.y.qq.com/cgi-bin/musicu.fcg',body,true))[k].data
}
function parse(row, src) {
  switch (src) {
    case '网易云': {
      const pic = (row.al || row.album || {}).picUrl
      return track(src,row.id,row.name,row.ar || row.artists,(row.dt || row.duration)/1000,pic ? pic+'?param=480y480' : '')
    }
    case '酷我': {
      const cover = row.web_albumpic_short ? 'https://img2.kuwo.cn/star/albumcover/'+row.web_albumpic_short : row.albumpic
      return track(src,String(row.MUSICRID || row.id || '').replace('MUSIC_',''),row.SONGNAME || row.name,row.ARTIST || row.artist,
        row.DURATION || row.duration,secure(cover).replace('/120/','/500/'))
    }
    case 'QQ音乐': {
      const mid = (row.album || {}).mid || row.albummid
      return track(src,row.songmid || row.mid,row.songname || row.title || row.name,row.singer,row.interval,
        mid ? 'https://y.gtimg.cn/music/photo_new/T002R500x500M000'+mid+'.jpg' : '')
    }
    case '酷狗': {
      const parts = (row.filename || '').split(' - ')
      return track(src,row.hash || row.FileHash,row.songname || row.SongName || parts[parts.length-1],
        row.singername || row.SingerName || (parts.length>1 ? parts[0] : ''),row.duration || row.Duration,(row.Image || '').replace('{size}','480'))
    }
    default: return track(src,row.id,row.name,row.artist,0,'',row.source,row.sign)
  }
}
export async function search(source, term) {
  let rows
  const q = enc(term)
  switch(source) {
    case '网易云':
      rows = (await get(NET+'api/cloudsearch/pc?type=1&limit=25&offset=0&s='+q)).result.songs
      break
    case '酷我':
      rows = (await get(KW+'search/searchMusicBykeyWord?vipver=1&client=kt&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&mobi=1&issubtitle=1&show_copyright_off=1&pn=0&rn=25&all='+q)).abslist
      break
    case 'QQ音乐':
      try {
        rows = (await qq('music.search.SearchCgiService','DoSearchForQQMusicMobile',
          {query:term,page_num:1,num_per_page:25,grp:1,highlight:0,search_type:0})).body.item_song
      } catch (_) {
        rows = (await get('https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key='+q)).data.song.itemlist
      }
      break
    case '酷狗':
      rows = (await get('https://mobilecdn.kugou.com/api/v3/search/song?format=json&page=1&pagesize=25&showtype=1&keyword='+q)).data.info
      break
    case '音乐库':
      rows = JSON.parse(await fetchText(INDEX,'types=search&count=15&pages=1&name='+q))
      break
    default: throw Error('未知音源')
  }
  return unique((rows || []).map(x => parse(x,source)))
}
async function direct(s) {
  const id = enc(s.id)
  switch(s.source) {
    case '网易云': {
      const row = (await get(NET+'api/song/enhance/player/url?ids=%5B'+id+'%5D&br=320000')).data[0]
      if (!row.freeTrialInfo && String(row.id) === s.id) return row.url
      break
    }
    case '酷我':
      for (const rate of ['320kmp3','128kmp3']) {
        const row = (await get('https://nmobi.kuwo.cn/mobi.s?f=web&type=convert_url_with_sign&br='+rate+'&rid='+id+
          '&source=kwplayerhd_ar_4.3.0.8_tianbao_T1A_qirui.apk&user=0')).data
        if (row && row.url && Number(row.duration || s.seconds)+8 >= s.seconds && /^(mp3|flac|m4a|ogg|wav)$/i.test(row.format)) return row.url
      }
      break
    case 'QQ音乐':
      for (const tier of ['M800','M500','C400']) {
        const result = await qq('music.vkey.GetVkey','UrlGetVkey',{guid:'1000000000',uin:'0',songmid:[s.id],songtype:[0],
          platform:'20',loginflag:1,filename:[tier+s.id+(tier==='C400'?'.m4a':'.mp3')]})
        const relative = result.midurlinfo[0].purl
        if (relative) return result.sip[0]+relative
      }
      break
    case '酷狗': {
      const row = await get('https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash='+id)
      if (!row.is_free_part && Number(row.timeLength || s.seconds)+8 >= s.seconds) return row.url
      break
    }
    case '音乐库': {
      const raw = await fetchText(INDEX,'types=url&source='+enc(s.provider)+'&id='+id+'&sign='+enc(s.signature))
      return raw.startsWith('http') ? raw : JSON.parse(raw).url
    }
  }
  return ''
}
export async function resolve(song, rejected) {
  let timer, settled = false
  const prefer = song.source !== '导入' && !rejected.includes(song.key)
  async function attempt(s) {
    if (settled || rejected.includes(s.key)) throw Error('跳过')
    const url = secure(await direct(s))
    if (!/^https:\/\/[a-z0-9.-]+\.[a-z]{2,}\//i.test(url) || /\.(mflac|mgg|qmc|ncm|kgm)(\?|$)/i.test(url)) throw Error('无有效地址')
    return {track:s,url}
  }
  async function fallback(src) {
    if (prefer) await new Promise(r => setTimeout(r,650))
    for (const term of new Set([(song.name+' '+song.artist.split(/[、/&]/)[0]).trim(),song.name])) {
      if (settled) break
      const rows = await search(src,term)
      for (const row of rows) {
        if (settled) break
        if (!matches(song,row) || (row.key===song.key && row.signature===song.signature)) continue
        try { return await attempt(row) } catch (_) { /* next release */ }
      }
    }
    throw Error('无匹配录音')
  }
  const jobs = sources.filter(src => src!==song.source || !prefer || src==='音乐库').map(fallback)
  if (prefer) jobs.push(attempt(song))
  try {
    return await Promise.race([Promise.any(jobs),new Promise((_,reject) => {
      timer = setTimeout(() => reject(Error('音源超时')),13000)
    })])
  } finally { settled = true; clearTimeout(timer) }
}

async function chart(id) {
  const list = (await get(NET+'api/playlist/detail?id='+id)).result
  const rows = list.tracks || []
  const ids = (list.trackIds || []).map(x => x.id)
  const lookup = new Map(rows.map(x => [x.id,x]))
  const missing = ids.filter(x => !lookup.has(x))
  for (let i=0;i<missing.length;i+=100) {
    const batch = missing.slice(i,i+100).map(id => ({id}))
    const detail = await get(NET+'api/v3/song/detail?c='+enc(JSON.stringify(batch)))
    for (const row of detail.songs) lookup.set(row.id,row)
  }
  const ordered = ids.length ? ids.map(x => lookup.get(x)).filter(Boolean) : rows
  return {name:clean(list.name),songs:unique(ordered.map(x => parse(x,'网易云')))}
}
export function shuffled(items) {
  const a = items.slice()
  for (let i=a.length-1;i>0;i--) {
    const j = Math.floor(Math.random()*(i+1))
    const temp = a[i]; a[i] = a[j]; a[j] = temp
  }
  return a
}
export async function daily() {
  const [a,b] = await Promise.all(['3779629','3778678'].map(id => chart(id).then(l => shuffled(l.songs)).catch(() => [])))
  const songs = []
  for (let i=0;i<Math.max(a.length,b.length);i++) {
    if (a[i]) songs.push(a[i])
    if (b[i]) songs.push(b[i])
  }
  return unique(songs).slice(0,20)
}
export function parseLrc(lrc) {
  const result = []
  const offset = Number((lrc.match(/\[offset:([+-]?\d+)\]/i) || [0,0])[1])
  for (const line of lrc.split(/[\r\n]+/)) {
    const pattern = /\[(\d+):(\d+)(?:[.:](\d+))?\]/g
    const text = line.replace(pattern,'').trim()
    if (!text) continue
    if (!line.startsWith('[')) result.push({time:-1,text})
    let m
    while ((m = pattern.exec(line))) {
      const time = 60000*Number(m[1])+1000*Number(m[2]+'.'+(m[3] || '0'))-offset
      result.push({time:Math.max(0,Math.round(time)),text})
    }
  }
  return result.sort((a,b) => a.time-b.time)
}
export async function lyrics(song) {
  const id = enc(song.id)
  try {
    switch(song.source) {
      case 'QQ音乐': {
        const data = await get('https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid='+id+'&format=json&nobase64=1')
        const lines = parseLrc(data.lyric.replace(/&#10;/g,'\n'))
        if (lines.length) return lines
        break
      }
      case '酷我': {
        const data = await get('https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId='+id+'&httpsStatus=1')
        if (data.data.lrclist.length) return data.data.lrclist.map(x => ({time:Math.round(x.time*1000),text:x.lineLyric}))
        break
      }
      case '音乐库': {
        const row = JSON.parse(await fetchText(INDEX,'types=lyric&id='+id+'&song='+id+'&source='+enc(song.provider)+'&sign='+enc(song.signature)))
        const lines = parseLrc(row.lyric)
        if (lines.length) return lines
      }
    }
  } catch (_) { /* look up matching lyrics below */ }
  const net = song.source==='网易云' ? song : (await search('网易云',song.name+' '+song.artist)).find(x => matches(song,x))
  if (!net) return []
  return parseLrc((await get(NET+'api/song/lyric?lv=1&kv=1&tv=-1&id='+enc(net.id))).lrc.lyric)
}

function fields(row, delimiter) {
  let value = '', quoted = false
  const cells = []
  for (let i=0;i<row.length;i++) {
    if (row[i]==='"') {
      if (quoted && row[i+1]==='"') { value+='"'; i++ }
      else quoted = !quoted
    } else if (row[i]===delimiter && !quoted) { cells.push(value.trim()); value='' }
    else value+=row[i]
  }
  return cells.concat(value.trim())
}
export function parseList(text) {
  if (/^[\[{]/.test(text)) {
    const doc = JSON.parse(text)
    const rows = Array.isArray(doc) ? doc : doc.tracks || doc.songs || doc.playlist.tracks
    return unique(rows.map(x => imported(x.title || x.name || (typeof x==='string'?x:''), x.artist || x.ar || x.artists || x.singer,x.seconds)))
  }
  const lines = text.split(/[\r\n]+/).map(x => x.trim()).filter(Boolean)
  const m3u = text.includes('#EXTINF:')
  const delimiter = lines[0].includes('\t') ? '\t' : lines[0].includes(';') ? ';' : ','
  const head = fields(lines[0],delimiter).map(norm)
  const ti = head.findIndex(x => ['trackname','name','title','歌名','歌曲名称','歌曲名'].includes(x))
  const ai = head.findIndex(x => ['artistname(s)','artist','artists','歌手','歌手名'].includes(x))
  const items = []
  for (const line of lines.slice(ti<0?0:1)) {
    if (m3u ? !line.startsWith('#EXTINF:') : line.startsWith('#')) continue
    const cells = fields(line,delimiter)
    if (!m3u && cells.length>1 && (ti>=0 || !line.includes(' - '))) {
      items.push(imported(cells[ti<0 ? 0 : ti],cells[ai<0 ? 1 : ai]))
    } else {
      const row = m3u ? line.slice(line.indexOf(',')+1) : line
      const split = row.indexOf(' - ')
      const sec = Number((line.match(/#EXTINF:(\d+)/) || [0,0])[1])
      items.push(imported(split<0 ? row : row.slice(split+3),split<0 ? '' : row.slice(0,split),sec))
    }
  }
  return unique(items)
}
export async function readList(input) {
  const text = input.trim()
  const url = (text.match(/https?:\/\/[^\s，。！）)<>《》]+/i) || [''])[0]
  if (!url || text.includes('#EXTINF:') || /^[\[{]/.test(text) || /^(?:track name|歌名|歌曲名称)[,;\t]/i.test(text)) {
    return {name:'导入的歌单',songs:parseList(text)}
  }
  const host = (url.match(/^https?:\/\/([^/]+)/i) || [])[1] || ''
  const domain = s => host===s || host.endsWith('.'+s)
  const pick = re => (url.match(re) || [])[1]
  if (domain('y.qq.com')) {
    const id = pick(/(?:\/playlist\/|[?&](?:disstid|id|tid)=)(\d+)/)
    if (!id) throw Error('请粘贴完整链接')
    const list = (await get('https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&disstid='+id+'&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq.json')).cdlist[0]
    return {name:clean(list.dissname),songs:unique(list.songlist.map(x => parse(x,'QQ音乐')))}
  }
  if (domain('music.163.com')) return chart(pick(/(?:\/playlist\/|[?&]id=)(\d+)/))
  if (domain('kugou.com') || domain('kuwo.cn')) {
    const kw = domain('kuwo.cn')
    const id = pick(/(?:\/special\/single\/|\/plist\/list\/|\/playlist_detail\/|\/playlist\/|[?&](?:specialid|pid)=)(\d+)/)
    if (!id) throw Error('请粘贴完整链接')
    let songs = [], name = kw ? '酷我歌单' : '酷狗歌单'
    for (let i=0;i<100;i++) {
      const data = kw ? await get('https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid='+id+'&pn='+i+'&rn=50&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=1&newver=1')
        : (await get('https://mobiles.kugou.com/api/v3/special/song?specialid='+id+'&page='+(i+1)+'&pagesize=50')).data
      name = clean(data.title || data.specialname || name)
      const rows = data.musiclist || data.info
      const count = songs.length
      songs = unique(songs.concat(rows.map(x => parse(x,kw?'酷我':'酷狗'))))
      if (count===songs.length || (data.total ? (i+1)*50>=Number(data.total) : rows.length<50)) break
    }
    return {name,songs}
  }
  if (host==='music.apple.com') {
    const html = await fetchText('https://music.apple.com/'+pick(/apple\.com\/([a-z]{2})\//)+'/playlist/a/'+pick(/\/(pl\.[\w-]+)/))
    const data = JSON.parse(html.match(/<script[^>]+id="serialized-server-data"[^>]*>([\s\S]*?)<\/script>/)[1])
    const parts = data.data[0].data.sections
    const header = parts.find(x => String(x.id).startsWith('playlist-detail-header'))
    const rows = parts.filter(x => String(x.id).startsWith('track-list - ')).flatMap(x => x.items)
    return {name:header ? header.items[0].title : 'Apple Music',songs:unique(rows.map(x => imported(x.title,x.artistName,x.duration/1000)))}
  }
  if (host==='open.spotify.com') {
    const html = await fetchText('https://open.spotify.com/embed/playlist/'+pick(/\/playlist\/([a-zA-Z0-9]+)/))
    const data = JSON.parse(html.match(/<script[^>]+id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/)[1]).props.pageProps.state.data.entity
    return {name:data.title,songs:unique(data.trackList.map(x => imported(x.title,x.subtitle,x.duration/1000)))}
  }
  if (domain('youtube.com') || host==='youtu.be') {
    const html = await fetchText('https://www.youtube.com/playlist?list='+pick(/[?&]list=([\w-]+)/))
    const data = JSON.parse(html.match(/var ytInitialData = (\{[\s\S]*?\});\s*<\/script>/)[1])
    let rows = data.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.sectionListRenderer.contents[0].itemSectionRenderer.contents
    if (rows[0].playlistVideoListRenderer) rows = rows[0].playlistVideoListRenderer.contents
    const songs = []
    for (const item of rows) {
      const row = item.playlistVideoRenderer
      if (row && row.isPlayable!==false) songs.push(imported(row.title.runs[0].text,row.shortBylineText?.runs?.[0]?.text?.replace(/ - Topic$/,'')))
      if (item.lockupViewModel) {
        const meta = item.lockupViewModel.metadata.lockupMetadataViewModel
        songs.push(imported(meta.title.content,meta.metadata?.contentMetadataViewModel?.metadataRows?.[0]?.metadataParts?.[0]?.text?.content))
      }
    }
    return {name:data.metadata.playlistMetadataRenderer.title,songs:unique(songs)}
  }
  throw Error('请使用公开歌单或清单文件')
}
