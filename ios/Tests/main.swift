import Foundation

var order = PlayOrder(size: 3, index: 1)
precondition(order.move(0) == 2 && order.move(0) == nil)
order = PlayOrder(size: 3, index: 2, mode: .loop)
precondition(order.move(0) == 0 && order.move(-1) == 2)
order = PlayOrder(size: 3, index: 1, mode: .one)
precondition(order.move(0) == 1 && order.move(1) == 2)
order = PlayOrder(size: 25, index: 12, mode: .shuffle)
var last = 12
for round in 0..<50 {
    var seen: Set<Int> = round == 0 ? [last] : []
    for _ in seen.count..<25 {
        let next = order.move(0)!
        precondition(next != last && seen.insert(next).inserted)
        precondition(order.move(-1) == last && order.move(1) == next)
        last = next
    }
}
let a = Track.imported("歌名", "B / A", 210)
precondition(a.matches(.imported("歌名", "A & B", 213)))
precondition(!a.matches(.imported("歌名 (Live)", "A & B", 213)))
precondition(!a.matches(.imported("歌名", "A & B", 230)))
let csv = try Catalog.parse("Track Name,Artist Name(s)\n\"Song, One\",Singer\nSong 2,A\nSong 2,A").unique
precondition(csv.count == 2 && csv[0].title == "Song, One" && csv[0].artist == "Singer")
let m3u = try Catalog.parse("#EXTM3U\n#EXTINF:121,Artist - Song\n/path/file.mp3")
precondition(m3u.count == 1 && m3u[0].seconds == 121)
let lines = Line.parse("[offset:100]\n[00:05.5][00:01.20]开头\n[00:02.110]下一句")
precondition(lines.count == 3 && abs(lines[0].time - 1.1) < 0.001)
print("LenoMusic iOS logic tests passed")
