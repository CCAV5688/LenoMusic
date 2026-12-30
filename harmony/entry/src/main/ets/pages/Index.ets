import { media } from '@kit.MediaKit'
import { fileIo as fs, picker } from '@kit.CoreFileKit'
import { request } from '@kit.BasicServicesKit'
import { common } from '@kit.AbilityKit'
import { promptAction } from '@kit.ArkUI'
import { Mode, PlayOrder } from '../common/Order'
import { Song, Playlist, AudioFile, Line, search, resolve, readList, daily, lyrics } from '../common/catalog.js'

enum Page { HOME, DOWNLOADS, SEARCH, DETAIL, MIX, HISTORY, CREATE, IMPORT, ADD, RENAME }

interface Library {
  lists: Playlist[]
  downloads: Song[]
  history: Song[]
  mix: Song[]
  day: string
  mode: Mode
}

const GREEN: string = '#087657'
const INK: string = '#152820'
const PALE: string = '#DEF4E8'
const MUTED: string = '#687970'
const MODES: string[] = ['顺序播放', '随机播放', '列表循环', '单曲循环']
const SOURCES: string[] = ['全部', '网易云', '酷我', 'QQ音乐', '酷狗', '音乐库']

function clock(ms: number): string {
  const seconds = Math.floor(ms/1000)
  return Math.floor(seconds/60) + ':' + (seconds%60 < 10 ? '0' : '') + seconds%60
}

@Entry
@Component
struct Index {
  @State private page: Page = Page.HOME
  @State private lists: Playlist[] = []
  @State private downloads: Song[] = []
  @State private history: Song[] = []
  @State private mix: Song[] = []
  @State private results: Song[] = []
  @State private preview: Song[] = []
  @State private selected: string[] = []
  @State private downloading: string[] = []
  @State private selecting: boolean = false
  @State private listIndex: number = 0
  @State private term: string = ''
  @State private input: string = ''
  @State private title: string = ''
  @State private filter: string = '全部'
  @State private status: string = ''
  @State private busy: boolean = false
  @State private current: Song | null = null
  @State private expanded: boolean = false
  @State private showLyrics: boolean = false
  @State private lines: Line[] = []
  @State private line: number = -1
  @State private mode: Mode = Mode.ORDER
  @State private playing: boolean = false
  @State private loading: boolean = false
  @State private tag: string = ''
  @State private duration: number = 0
  @State private elapsedMs: number = 0
  private context: common.UIAbilityContext = this.getUIContext().getHostContext() as common.UIAbilityContext
  private day: string = ''
  private back: Page[] = []
  private songToAdd: Song | null = null
  private token: number = 0
  private requestId: number = 0
  private queue: Song[] = []
  private order: PlayOrder = new PlayOrder()
  private av?: media.AVPlayer
  private opened?: fs.File
  private failed: number = 0
  private continuous: boolean = false
  private rejected: string[] = []
  private sourceKey: string = ''
  private watchdog: number = -1
  private lyricScroll: Scroller = new Scroller()
  private manualUntil: number = 0
  private finished: boolean = false
  private dragging: boolean = false
  private writeTimer: number = -1

  aboutToAppear(): void {
    const path = this.context.filesDir + '/library.json'
    try {
      if (!fs.accessSync(path)) return
      const data = JSON.parse(fs.readTextSync(path)) as Library
      this.lists = data.lists
      this.history = data.history
      this.downloads = data.downloads.filter((s: Song) => !!s.file && fs.accessSync(this.context.filesDir+'/'+s.file))
      this.mix = data.mix
      this.day = data.day
      this.mode = data.mode
    } catch (_) { this.toast('未能读取音乐资料库') }
  }

  aboutToDisappear(): void {
    this.closePlayer()
    if (this.writeTimer >= 0) { clearTimeout(this.writeTimer); this.persist() }
  }

  private save(): void {
    clearTimeout(this.writeTimer)
    this.writeTimer = setTimeout(() => this.persist(), 120)
  }

  private persist(): void {
    this.writeTimer = -1
    const path = this.context.filesDir + '/library.json'
    const data: Library = { lists:this.lists, history:this.history, downloads:this.downloads,
      mix:this.mix, day:this.day, mode:this.mode }
    try {
      const file = fs.openSync(path+'.tmp', fs.OpenMode.CREATE | fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC)
      try { fs.writeSync(file.fd, JSON.stringify(data)) } finally { fs.closeSync(file) }
      fs.renameSync(path+'.tmp', path)
    } catch (_) { this.toast('保存失败，请检查存储空间') }
  }

  private toast(message: string): void {
    try { this.getUIContext().getPromptAction().showToast({ message:message }) }
    catch (_) { this.status = message }
  }

  private go(next: Page): void {
    if (next === Page.HOME || next === Page.DOWNLOADS) this.back = []
    else this.back.push(this.page)
    this.page = next
    this.selecting = false
    this.selected = []
    this.status = ''
    this.busy = false
    this.requestId++
    if (next === Page.IMPORT) { this.input = ''; this.preview = []; this.title = '' }
    if (next === Page.CREATE) this.title = ''
    if (next === Page.RENAME) this.title = this.lists[this.listIndex].name
    if (next === Page.MIX) this.refreshMix(false)
  }

  onBackPress(): boolean {
    if (this.expanded) { this.expanded = false; return true }
    if (this.selecting) { this.selecting = false; this.selected = []; return true }
    if (this.back.length === 0) return false
    this.page = this.back.pop()!
    this.busy = false
    this.status = ''
    this.requestId++
    return true
  }

  private rows(): Song[] {
    switch (this.page) {
      case Page.DETAIL: return this.lists[this.listIndex].songs
      case Page.SEARCH: return this.filter === '全部' ? this.results : this.results.filter((s: Song) => s.source === this.filter)
      case Page.DOWNLOADS: return this.downloads
      case Page.MIX: return this.mix
      case Page.HISTORY: return this.history
      default: return []
    }
  }

  private select(id: string): void {
    if (this.selected.includes(id)) this.selected = this.selected.filter((s: string) => s !== id)
    else this.selected.push(id)
  }

  private deleteSelected(): void {
    if (!this.selected.length) return
    this.getUIContext().showAlertDialog({
      title:'确认删除 ' + this.selected.length + ' 项？',
      message:this.page === Page.DOWNLOADS ? '将同时删除本地音频文件' : '此操作无法撤销',
      primaryButton:{ value:'取消', action:() => {} },
      secondaryButton:{ value:'删除', fontColor:'#B04636', action:() => {
        switch (this.page) {
          case Page.HOME:
            this.lists = this.lists.filter((p: Playlist, i: number) => !this.selected.includes(String(i)))
            break
          case Page.DOWNLOADS:
            this.downloads = this.downloads.filter((s: Song) => {
              if (!this.selected.includes(s.key)) return true
              try {
                if (s.file) fs.unlinkSync(this.context.filesDir+'/'+s.file)
                return false
              } catch (_) { this.toast('部分文件删除失败'); return true }
            })
            break
          case Page.DETAIL:
            this.lists[this.listIndex].songs = this.rows().filter((s: Song) => !this.selected.includes(s.key))
            this.lists = this.lists.slice()
            break
        }
        this.selecting = false
        this.selected = []
        this.save()
      }}
    })
  }

  private create(): void {
    let name = this.title.trim()
    if (!name) { this.toast('请填写歌单名称'); return }
    if (this.page === Page.RENAME) {
      this.lists[this.listIndex].name = name
      this.lists = this.lists.slice()
    } else {
      let i = 2
      while (this.lists.some((p: Playlist) => p.name === name)) name = this.title.trim() + ' (' + (i++) + ')'
      const songs: Song[] = this.page === Page.IMPORT ? this.preview : (this.songToAdd ? [this.songToAdd] : [])
      this.lists.unshift({ name:name, songs:songs })
      if (this.back[this.back.length-1] === Page.ADD) this.back.pop()
      if (this.back.includes(Page.DETAIL)) this.listIndex++
    }
    this.songToAdd = null
    this.save()
    this.onBackPress()
  }

  private addSong(song: Song): void {
    this.songToAdd = song
    this.expanded = false
    this.go(Page.ADD)
  }

  private async importList(file: boolean): Promise<void> {
    const id = ++this.requestId
    this.busy = true
    try {
      let input = this.input
      if (file) {
        const choose = new picker.DocumentViewPicker(this.context)
        const options = new picker.DocumentSelectOptions()
        options.maxSelectNumber = 1
        const paths = await choose.select(options)
        if (!paths.length) return
        const handle = await fs.open(paths[0],fs.OpenMode.READ_ONLY)
        try {
          if ((await fs.stat(handle.fd)).size > 8388608) throw Error('清单过大')
          input = await fs.readText(paths[0])
        } finally { await fs.close(handle) }
      }
      const list: Playlist = await readList(input)
      if (id !== this.requestId) return
      if (!list.songs.length) throw Error('清单为空')
      this.preview = list.songs
      this.title = list.name
    } catch (_) { this.toast('读取失败，请选择公开歌单或 UTF-8 清单文件') }
    finally { if (id === this.requestId) this.busy = false }
  }

  private async refreshMix(force: boolean): Promise<void> {
    const today = new Date().toDateString()
    if (!force && this.mix.length && this.day === today) return
    const id = ++this.requestId
    this.busy = true
    try {
      const rows: Song[] = await daily()
      if (id !== this.requestId) return
      if (!rows.length) { this.toast('推荐暂时不可用'); return }
      this.mix = rows
      this.day = today
      this.save()
    } finally { if (id === this.requestId) this.busy = false }
  }

  private find(): void {
    const term = this.term.trim()
    if (!term) return
    const id = ++this.requestId
    this.results = []
    this.status = ''
    let pending = SOURCES.length-1
    this.busy = true
    SOURCES.slice(1).forEach(async (source: string) => {
      try {
        const hits: Song[] = await search(source,term)
        if (id === this.requestId) this.results = this.results.concat(hits)
      } catch (_) {
        if (id === this.requestId && this.filter === source) this.status = '当前音源暂不可用'
      } finally {
        pending--
        if (!pending && id === this.requestId) this.busy = false
      }
    })
  }

  private chooseMode(): void {
    this.getUIContext().getPromptAction().showActionMenu({ title:'播放模式', buttons:[
      { text:'顺序播放',color:GREEN }, { text:'随机播放',color:GREEN },
      { text:'列表循环',color:GREEN }, { text:'单曲循环',color:GREEN }
    ] }).then((item: promptAction.ActionMenuSuccessResponse) => {
      if (item.index === this.mode || item.index < 0 || item.index >= MODES.length) return
      this.mode = item.index
      const key = this.current?.key
      this.order.reset(this.queue.length,this.queue.findIndex((s: Song) => s.key === key),this.mode)
      this.save()
    }).catch(() => {})
  }

  private start(index: number): void {
    this.queue = this.rows().slice()
    if (!this.queue.length) return
    if (index < 0) index = this.mode === Mode.SHUFFLE ? Math.floor(Math.random()*this.queue.length) : 0
    this.order.reset(this.queue.length,index,this.mode)
    this.failed = 0
    this.continuous = this.page !== Page.SEARCH
    this.load(index)
  }

  private load(index: number): void {
    this.finished = false
    this.current = this.queue[index]
    this.rejected = []
    this.elapsedMs = 0
    this.duration = this.current.seconds*1000
    this.lines = []
    this.line = -1
    this.connect(this.queue[index],true)
  }

  private closePlayer(): void {
    this.token++
    clearTimeout(this.watchdog)
    const opened = this.opened
    const old = this.av
    this.av = undefined
    this.opened = undefined
    const close = (): void => {
      try { if (opened) fs.closeSync(opened) }
      catch (_) { this.toast('关闭本地文件失败') }
    }
    if (old) old.release().catch(() => {}).finally(close)
    else close()
    this.playing = false
    this.loading = false
  }

  private async connect(song: Song, localFirst: boolean): Promise<void> {
    this.closePlayer()
    const version = this.token
    this.loading = true
    this.tag = localFirst ? '正在连接音源…' : '正在切换音源…'
    this.sourceKey = ''
    const start = this.elapsedMs
    const local = this.downloads.find((s: Song) => s.key === song.key)
    let audio: AudioFile = { track:song, url:'' }
    try {
      if (localFirst && local?.file && fs.accessSync(this.context.filesDir+'/'+local.file)) {
        this.opened = fs.openSync(this.context.filesDir+'/'+local.file,fs.OpenMode.READ_ONLY)
      } else {
        audio = await resolve(song,this.rejected.slice())
        if (version !== this.token) return
        this.sourceKey = audio.track.key
      }
      const av = await media.createAVPlayer()
      if (version !== this.token) { await av.release(); return }
      this.av = av
      this.watchdog = setTimeout(() => this.retry(version), 10000)
      av.on('error', () => this.retry(version))
      av.on('stateChange', async (state: string) => {
        if (version !== this.token) return
        try {
          switch (state) {
            case 'initialized':
              await av.prepare()
              break
            case 'prepared':
              clearTimeout(this.watchdog)
              if (av.duration > 0 && song.seconds >= 60 && av.duration + 9000 < song.seconds*1000) {
                this.retry(version)
                return
              }
              this.duration = av.duration > 0 ? av.duration : song.seconds*1000
              this.tag = this.opened ? '本地文件' : audio.track.source
              if (start > 0 && start < this.duration) av.seek(start)
              await av.play()
              if (version !== this.token) return
              this.history = [song].concat(this.history.filter((s: Song) => s.key !== song.key)).slice(0,100)
              this.save()
              lyrics(audio.track).then((lines: Line[]) => {
                if (version === this.token) this.lines = lines
              }).catch(() => {})
              break
            case 'playing':
              this.loading = false
              this.playing = true
              this.failed = 0
              break
            case 'paused': this.playing = false; break
            case 'completed':
              if (this.mode === Mode.ONE) { await av.play(); return }
              this.continuous = true
              this.skip(0)
              break
          }
        } catch (_) { this.retry(version) }
      })
      av.on('timeUpdate', (ms: number) => {
        if (version !== this.token || this.dragging) return
        this.elapsedMs = ms
        let idx = -1
        for (let i=0; i<this.lines.length && this.lines[i].time<=ms; i++) if (this.lines[i].time>=0) idx = i
        if (idx !== this.line) {
          this.line = idx
          if (idx>=0 && this.expanded && this.showLyrics && Date.now()>this.manualUntil) {
            this.lyricScroll.scrollToIndex(idx,true,ScrollAlign.CENTER)
          }
        }
      })
      if (this.opened) av.fdSrc = { fd:this.opened.fd }
      else av.url = audio.url
    } catch (_) { if (version === this.token) this.fail() }
  }

  private retry(version: number): void {
    if (version !== this.token || !this.current) return
    if (this.sourceKey) this.rejected.push(this.sourceKey)
    if (this.rejected.length >= 3) this.fail()
    else this.connect(this.current,false)
  }

  private fail(): void {
    this.closePlayer()
    this.failed++
    if (this.continuous && this.mode !== Mode.ONE && this.failed < this.queue.length) {
      const next = this.order.move(0)
      if (next >= 0) { this.load(next); this.toast('上一首暂不可用，已跳过'); return }
    }
    this.tag = '暂时无法播放，点击重试'
    this.toast(this.tag)
  }

  private skip(step: number): void {
    const index = this.order.move(step)
    if (index < 0) { this.finished = true; this.closePlayer(); return }
    if (step !== 0) this.failed = 0
    this.load(index)
  }

  private async toggle(): Promise<void> {
    if (!this.current) return
    if (this.loading) { this.closePlayer(); this.tag = '已暂停'; return }
    if (this.finished) { this.order.reset(this.queue.length,0,this.mode); this.load(0); return }
    if (!this.av) { this.failed = 0; this.rejected = []; this.connect(this.current,true); return }
    const version = this.token
    try {
      if (this.playing) await this.av.pause()
      else await this.av.play()
    } catch (_) { this.retry(version) }
  }

  private async download(song: Song): Promise<void> {
    if (this.downloading.includes(song.key)) return
    if (this.downloads.some((s: Song) => s.key === song.key)) { this.toast('已保存在下载'); return }
    this.downloading.push(song.key)
    this.toast('准备下载')
    try {
      const audio = await resolve(song,[])
      const file = 'audio-'+Date.now()+'-'+Math.floor(Math.random()*1000000)
      const temp = this.context.cacheDir+'/'+file
      const task = await request.downloadFile(this.context, { url:audio.url, filePath:temp })
      await new Promise<void>((done,reject) => {
        task.on('complete', () => done())
        task.on('fail', () => reject(new Error('下载失败')))
      })
      if ((await fs.stat(temp)).size < Math.max(131072,song.seconds*8000)) {
        await fs.unlink(temp)
        throw Error('音频不完整')
      }
      await fs.rename(temp,this.context.filesDir+'/'+file)
      const copy = JSON.parse(JSON.stringify(song)) as Song
      copy.file = file
      this.downloads.unshift(copy)
      this.save()
      this.toast('下载完成')
    } catch (_) { this.toast('下载失败，请稍后重试') }
    finally { this.downloading = this.downloading.filter((s: string) => s !== song.key) }
  }

  @Builder
  private cover(url: string, size: number) {
    Stack() {
      Text('♫').fontSize(Math.min(56,this.expanded?48:20)).fontColor(GREEN)
      if (url) {
        Image(url).width('100%').height('100%').objectFit(ImageFit.Cover)
      }
    }.width(size).height(size).backgroundColor(PALE).borderRadius(size>100?24:11).clip(true)
  }

  @Builder
  private header() {
    Row({ space:12 }) {
      if (this.back.length) {
        Text('‹').fontSize(36).width(32).fontColor(INK).onClick(() => { this.onBackPress() })
      } else {
        Text('▏▎▍').fontSize(18).fontColor(GREEN)
      }
      Text(this.heading()).fontSize(22).fontWeight(FontWeight.Bold).fontColor(INK)
        .layoutWeight(1).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis})
      if (this.page === Page.HOME) {
        Text('最近播放').fontColor(GREEN).fontSize(14).onClick(() => this.go(Page.HISTORY))
      } else if (this.page === Page.MIX) {
        Text('换一批').fontColor(GREEN).onClick(() => this.refreshMix(true))
      } else if (this.page === Page.DETAIL) {
        Text('重命名').fontColor(GREEN).fontSize(14).onClick(() => this.go(Page.RENAME))
      } else if (this.page === Page.DOWNLOADS) {
        Text('搜索').fontColor(GREEN).onClick(() => this.go(Page.SEARCH))
      }
    }.width('100%').height(60)
  }

  private heading(): string {
    switch (this.page) {
      case Page.HOME: return '我的歌单'
      case Page.SEARCH: return '搜索'
      case Page.DOWNLOADS: return '我的下载'
      case Page.DETAIL: return this.lists[this.listIndex]?.name || '歌单'
      case Page.CREATE: return '新建歌单'
      case Page.IMPORT: return '导入歌单'
      case Page.ADD: return '添加到歌单'
      case Page.MIX: return '每日推荐'
      case Page.RENAME: return '重命名歌单'
      case Page.HISTORY: return '最近播放'
    }
  }

  @Builder
  private actions() {
    Row({space:8}) {
      if (this.selecting) {
        Button('全选').backgroundColor(PALE).fontColor(GREEN).onClick(() => {
          this.selected = this.page === Page.HOME ? this.lists.map((p: Playlist,i: number) => String(i)) :
            this.rows().map((s: Song) => s.key)
        })
        Button('删除 '+this.selected.length).fontColor('#AE413C').backgroundColor('#FDEBE8')
          .onClick(() => this.deleteSelected())
      } else if (this.page === Page.HOME || this.page === Page.ADD) {
        Button('＋ 新建').fontSize(14).backgroundColor(GREEN).onClick(() => {
          if (this.page === Page.HOME) this.songToAdd = null
          this.go(Page.CREATE)
        })
        if (this.page === Page.HOME) {
          Button('导入').fontSize(14).fontColor(GREEN).backgroundColor(PALE).onClick(() => this.go(Page.IMPORT))
        }
      } else {
        Button('播放全部').fontSize(14).backgroundColor(GREEN).onClick(() => this.start(-1))
        Button(MODES[this.mode]).fontSize(14).fontColor(GREEN).backgroundColor(PALE).onClick(() => this.chooseMode())
      }
      Blank()
      if (this.page === Page.HOME || this.page === Page.DETAIL || this.page === Page.DOWNLOADS) {
        Text(this.selecting ? '完成' : '多选').fontSize(14).fontColor(GREEN).height(46)
          .onClick(() => { this.selecting = !this.selecting; this.selected=[] })
      }
    }.width('100%').height(58)
  }

  @Builder
  private home() {
    if (this.page === Page.HOME) {
      Text('搜索歌曲、歌手').fontSize(15).fontColor(MUTED).width('100%').height(46)
        .backgroundColor('#EDF2EF').borderRadius(16).padding({left:18})
        .onClick(() => this.go(Page.SEARCH))
      Row() {
        Column({space:6}) {
          Text('每日推荐').fontSize(22).fontWeight(FontWeight.Bold).fontColor(INK)
          Text('新歌榜  ·  热歌榜').fontSize(13).fontColor(GREEN)
          Text('▶   听一听').fontSize(13).fontWeight(FontWeight.Medium).fontColor(Color.White)
            .padding({left:15,right:15,top:7,bottom:7}).backgroundColor(GREEN).borderRadius(18)
        }.alignItems(HorizontalAlign.Start)
        Blank()
        Stack() {
          Circle({width:106,height:106}).fill('#153C35')
          Circle({width:90,height:90}).fill(Color.Transparent).stroke('#355950').strokeWidth(1)
          Circle({width:74,height:74}).fill(Color.Transparent).stroke('#41645D').strokeWidth(1)
          Circle({width:42,height:42}).fill('#FFD387')
          Circle({width:12,height:12}).fill('#14342A')
        }
      }.width('100%').height(130).padding({left:20,right:20}).borderRadius(22).margin({top:14,bottom:6})
        .linearGradient({angle:115,colors:[['#DEF4DC',0],['#AFE5D5',1]]}).onClick(() => this.go(Page.MIX))
    }
    this.actions()
    List({space:9}) {
      ForEach(this.lists,(p: Playlist, i: number) => {
        ListItem() {
          Row({space:14}) {
            if (this.selecting) { Text(this.selected.includes(String(i))?'●':'○').fontColor(GREEN) }
            this.cover(p.songs[0]?.cover || '',56)
            Column({space:6}) {
              Text(p.name).fontSize(17).fontWeight(FontWeight.Medium).fontColor(INK).maxLines(1)
              Text(p.songs.length+' 首歌曲').fontSize(13).fontColor(MUTED)
            }.alignItems(HorizontalAlign.Start).layoutWeight(1)
            Text('›').fontSize(24).fontColor(MUTED)
          }.width('100%').height(68).onClick(() => {
            if (this.selecting) this.select(String(i))
            else if (this.page === Page.ADD && this.songToAdd) {
              const song = this.songToAdd
              if (p.songs.some((s: Song) => s.key === song.key)) this.toast('歌曲已在歌单中')
              else { this.lists[i].songs.push(song); this.lists = this.lists.slice(); this.save(); this.toast('已添加') }
              this.songToAdd = null
              this.onBackPress()
            } else { this.listIndex = i; this.go(Page.DETAIL) }
          })
        }
      }, (p: Playlist, i: number) => i+'-'+p.name+'-'+p.songs.length)
    }.layoutWeight(1).width('100%')
  }

  @Builder
  private editor() {
    if (this.page === Page.IMPORT && !this.preview.length) {
      TextArea({text:this.input,placeholder:'粘贴公开歌单链接，或每行填写「歌手 - 歌名」'})
        .height(156).onChange((value: string) => { this.input = value })
      Button(this.busy ? '正在读取…' : '读取歌单').width('100%').margin({top:16}).backgroundColor(GREEN)
        .enabled(!this.busy).onClick(() => this.importList(false))
      Button('选择清单文件').width('100%').margin({top:12}).backgroundColor(PALE).fontColor(GREEN)
        .enabled(!this.busy).onClick(() => this.importList(true))
    } else {
      TextInput({text:this.title,placeholder:'歌单名称'}).maxLength(60).onChange((value:string) => { this.title = value })
      if (this.page === Page.IMPORT) {
        Text(this.preview.length+' 首 · 保留原顺序').fontColor(GREEN).margin(15)
        ForEach(this.preview.slice(0,5),(s: Song) => {
          Text(s.name+'   '+s.artist).fontColor(MUTED).fontSize(14).maxLines(1).width('100%').height(36)
        })
      }
      Button(this.page === Page.IMPORT ? '确认导入' : '保存').width('100%').margin({top:18}).backgroundColor(GREEN)
        .onClick(() => this.create())
    }
    Blank()
  }

  @Builder
  private songTitle(song: Song, subtitle: string) {
    Column({space:4}) {
      Text(song.name).fontSize(16).fontWeight(FontWeight.Medium).fontColor(this.current?.key === song.key ? GREEN : INK)
        .maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis})
      Text(subtitle).fontSize(12).fontColor(MUTED).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis})
    }.alignItems(HorizontalAlign.Start).layoutWeight(1)
  }

  @Builder
  private tracks() {
    if (this.page === Page.SEARCH) {
      Search({value:this.term,placeholder:'搜索歌曲、歌手'}).searchButton('搜索')
        .onChange((value: string) => { this.term = value }).onSubmit(() => this.find())
      Scroll() {
        Row({space:8}) {
          ForEach(SOURCES,(s: string) => {
            Button(s).height(34).fontSize(13).fontColor(this.filter===s ? Color.White : GREEN)
              .backgroundColor(this.filter===s ? GREEN : PALE)
              .onClick(() => { this.filter=s; this.status='' })
          })
        }
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).height(56).width('100%')
    } else if (this.rows().length) { this.actions() }
    if (this.busy) { LoadingProgress().width(28).height(28).color(GREEN) }
    if (!this.rows().length && !this.busy) {
      Text(this.status || (this.page===Page.SEARCH ? '输入歌名或切换音源' : '暂无歌曲')).fontSize(14)
        .fontColor(MUTED).margin({top:60})
      if (this.page!==Page.SEARCH) {
        Button('去搜索').backgroundColor(PALE).fontColor(GREEN).margin(15).onClick(() => this.go(Page.SEARCH))
      }
    }
    List() {
      ForEach(this.rows(),(s: Song, i: number) => {
        ListItem() {
          Row({space:12}) {
            if (this.selecting) { Text(this.selected.includes(s.key)?'●':'○').fontColor(GREEN) }
            Row({space:12}) {
              this.cover(s.cover,46)
              this.songTitle(s,this.page===Page.SEARCH ? s.source+' · '+s.artist : s.artist)
            }.layoutWeight(1).onClick(() => {
              if (this.selecting) this.select(s.key)
              else this.start(i)
            })
            if (!this.selecting) {
              if (this.page!==Page.DOWNLOADS) {
                Text(this.downloading.includes(s.key) ? '…' : '↓').fontSize(22).fontColor(MUTED)
                  .width(32).height(44).textAlign(TextAlign.Center).onClick(() => this.download(s))
              }
              Text('＋').fontSize(21).fontColor(GREEN).width(34).height(44).onClick(() => this.addSong(s))
            }
          }.width('100%').height(66)
        }
      },(s: Song,i: number) => this.page+'-'+i+'-'+s.key)
    }.layoutWeight(1).width('100%')
  }

  @Builder
  private mini(s: Song) {
    Row({space:12}) {
      Row({space:12}) {
        this.cover(s.cover,44)
        this.songTitle(s,this.loading ? this.tag : s.artist)
      }.layoutWeight(1).onClick(() => { this.expanded = true })
      Text(this.playing || this.loading ? 'Ⅱ' : '▶').fontColor(GREEN).fontSize(21).width(36).height(44)
        .onClick(() => this.toggle())
      Text('▶|').fontColor(INK).fontSize(17).height(44).width(36).onClick(() => this.skip(1))
    }.width('100%').height(66).padding({left:10,right:8}).borderRadius(16).backgroundColor('#EAF5EF')
  }

  @Builder
  private full(s: Song) {
    Row() {
      Text('⌄').fontSize(27).width(50).height(44).onClick(() => { this.expanded = false })
      Blank()
      Text('歌曲').fontColor(!this.showLyrics ? GREEN : MUTED).fontWeight(FontWeight.Medium)
        .padding(10).onClick(() => { this.showLyrics = false })
      Text('歌词').fontColor(this.showLyrics ? GREEN : MUTED).fontWeight(FontWeight.Medium)
        .padding(10).onClick(() => { this.showLyrics = true })
      Blank()
      Text('＋').fontSize(24).width(50).textAlign(TextAlign.End).onClick(() => this.addSong(s))
    }.height(56).width('100%')
    if (this.showLyrics) {
      List({space:20,scroller:this.lyricScroll}) {
        if (!this.lines.length) {
          ListItem() { Text('暂无歌词').fontColor(MUTED).width('100%').textAlign(TextAlign.Center) }
        }
        ForEach(this.lines,(line: Line,i: number) => {
          ListItem() {
            Text(line.text).fontSize(17).fontColor(this.line===i ? GREEN : MUTED).fontWeight(this.line===i ? FontWeight.Bold : FontWeight.Normal)
              .width('100%').textAlign(TextAlign.Center).onClick(() => {
                if (line.time >= 0 && this.av && !this.loading) this.av.seek(line.time)
              })
          }
        },(line: Line,i: number) => i+'-'+line.time+'-'+line.text)
      }.layoutWeight(1).width('100%').scrollBar(BarState.Off)
        .onTouch((event:TouchEvent) => { if (event.type===TouchType.Move) this.manualUntil=Date.now()+3000 })
        .onAppear(() => { if (this.line >= 0) this.lyricScroll.scrollToIndex(this.line,false,ScrollAlign.CENTER) })
    } else {
      Stack() { this.cover(s.cover,274) }.width('100%').layoutWeight(1).onClick(() => { this.showLyrics=true })
    }
    Text(s.name).fontWeight(FontWeight.Bold).fontSize(23).fontColor(INK).maxLines(1)
      .textOverflow({overflow:TextOverflow.Ellipsis}).margin({top:18,bottom:7})
    Text(s.artist).fontColor(MUTED).fontSize(15).maxLines(1)
    Text(this.tag).fontColor(GREEN).fontSize(12).backgroundColor(PALE).borderRadius(14)
      .padding({left:10,right:10,top:4,bottom:4}).margin({top:10,bottom:15})
    Slider({value:this.elapsedMs,min:0,max:Math.max(1,this.duration),step:1})
      .blockColor(GREEN).selectedColor(GREEN).enabled(!this.loading && this.duration>0)
      .onChange((value: number,mode: SliderChangeMode) => {
        this.elapsedMs=value
        this.dragging = mode===SliderChangeMode.Begin || mode===SliderChangeMode.Moving
        if (!this.dragging && this.av) this.av.seek(value)
      })
    Row() {
      Text(clock(this.elapsedMs)).fontColor(MUTED).fontSize(13)
      Blank()
      Text(clock(this.duration)).fontColor(MUTED).fontSize(13)
    }.width('95%')
    Row() {
      Text('＋').fontSize(24).fontColor(MUTED).padding(9).onClick(() => this.addSong(s))
      Text('|◀').fontSize(19).padding(10).fontColor(INK).onClick(() => this.skip(-1))
      Button(this.playing || this.loading ? 'Ⅱ' : '▶').backgroundColor(GREEN).width(66).height(66).fontSize(24)
        .onClick(() => this.toggle())
      Text('▶|').fontSize(19).padding(10).fontColor(INK).onClick(() => this.skip(1))
      Text('↓').fontSize(25).fontColor(MUTED).padding(12).onClick(() => this.download(s))
    }.width('100%').height(100).justifyContent(FlexAlign.SpaceBetween)
    Button(MODES[this.mode]).fontSize(14).fontColor(GREEN).backgroundColor(PALE).margin({bottom:20})
      .onClick(() => this.chooseMode())
  }

  build() {
    Column() {
      if (this.expanded && this.current) {
        this.full(this.current)
      } else {
        this.header()
        if (this.page===Page.HOME || this.page===Page.ADD) {
          this.home()
        } else if (this.page===Page.CREATE || this.page===Page.IMPORT || this.page===Page.RENAME) {
          this.editor()
        } else {
          this.tracks()
        }
        if (this.current) { this.mini(this.current) }
        if (this.page===Page.HOME || this.page===Page.DOWNLOADS) {
          Row() {
            Text('歌单').fontColor(this.page===Page.HOME ? GREEN : MUTED).fontWeight(FontWeight.Bold)
              .textAlign(TextAlign.Center).layoutWeight(1).height(54).onClick(() => this.go(Page.HOME))
            Text('下载').fontColor(this.page===Page.DOWNLOADS ? GREEN : MUTED).fontWeight(FontWeight.Bold)
              .textAlign(TextAlign.Center).layoutWeight(1).height(54).onClick(() => this.go(Page.DOWNLOADS))
          }.width('100%')
        }
      }
    }.width('100%').height('100%').backgroundColor('#FAFBF9').padding({left:18,right:18,top:8,bottom:8})
  }
}
