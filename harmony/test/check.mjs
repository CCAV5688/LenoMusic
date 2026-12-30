import { readFileSync } from 'node:fs'
import { strict as assert } from 'node:assert'
import { stripTypeScriptTypes } from 'node:module'

const source = file => readFileSync(new URL('../entry/src/main/ets/common/'+file,import.meta.url),'utf8')
const load = code => import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'))
const { Mode, PlayOrder } = await load(stripTypeScriptTypes(source('Order.ets'), { mode:'transform' }))
const catalog = await load(source('catalog.js').replace("import http from '@ohos.net.http'", 'const http = globalThis.testHttp'))
const order = new PlayOrder()
order.reset(3,1,Mode.ORDER)
assert.equal(order.move(0),2)
assert.equal(order.move(0),-1)
order.reset(3,2,Mode.LOOP)
assert.equal(order.move(0),0)
order.reset(3,2,Mode.ONE)
assert.equal(order.move(0),2)
assert.equal(order.move(1),0)
order.reset(25,12,Mode.SHUFFLE)
let last = 12
for(let i=0;i<50;i++){
  const seen = new Set(i === 0 ? [last] : [])
  while(seen.size<25){
    const current = order.move(0)
    assert.notEqual(current,last)
    assert.ok(!seen.has(current))
    assert.equal(order.move(-1),last)
    assert.equal(order.move(1),current)
    seen.add(current)
    last=current
  }
}
const a = catalog.parseList('A & B - 歌名')[0]
assert.ok(catalog.matches(a,catalog.parseList('B / A - 歌名')[0]))
assert.ok(!catalog.matches(a,catalog.parseList('B / A - 歌名 (Live)')[0]))
assert.ok(!catalog.matches(a,catalog.parseList('AB - 歌名')[0]))
const csv = catalog.parseList('Track Name,Artist Name(s)\n"Song, One",A\nSong,B\nSong,B')
assert.equal(csv.length,2)
assert.equal(csv[0].name,'Song, One')
assert.equal(catalog.parseList('#EXTM3U\n#EXTINF:121,Artist - Song\n/path/file.mp3')[0].seconds,121)
assert.deepEqual(catalog.parseLrc('[offset:100]\n[00:05.5][00:01.20]开头\n[00:02.110]下一句').map(x=>x.time),[1100,2010,5400])
console.log('HarmonyOS queue, matching, import and lyric tests passed')
