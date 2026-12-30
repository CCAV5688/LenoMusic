import Foundation

extension Catalog {
    static func lyrics(_ song: Track, resolved: Track) async -> [Line] {
        for row in [song, resolved].unique {
            if let text = try? await lyric(row), !text.isEmpty { return text }
        }
        if let rows = try? await search(.net, song.query), let match = rows.first(where: song.matches) {
            return (try? await lyric(match)) ?? []
        }
        return []
    }

    static func lyric(_ song: Track) async throws -> [Line] {
        let id = song.key.q
        switch song.source {
        case .net:
            return try await Line.parse(get(net + "api/song/lyric?id=\(id)&lv=1&kv=1&tv=-1")["lrc"]["lyric"].string)
        case .qq:
            let text = try await get("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=\(id)&format=json&nobase64=1")["lyric"].string
            return Line.parse(text.replacingOccurrences(of: "&#10;", with: "\n"))
        case .kw:
            let rows = try await get("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=\(id)&httpsStatus=1")["data"]["lrclist"].rows
            return rows.enumerated().map { i, row in
                Line(id: i, time: Double(row["time"].string) ?? -1, text: row["lineLyric"].string)
            }
        case .kg:
            let key = (song.title + " - " + song.artist).q
            let item = try await get("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=\(key)&duration=\(song.seconds*1000)&hash=\(id)")["candidates"].first
            let url = "https://lyrics.kugou.com/download?ver=1&client=pc&fmt=lrc&charset=utf8&id=\(item["id"].string.q)&accesskey=\(item["accesskey"].string.q)"
            let content = try await get(url)["content"].string
            guard let bytes = Data(base64Encoded: content, options: .ignoreUnknownCharacters) else { return [] }
            return Line.parse(String(decoding: bytes, as: UTF8.self))
        case .index:
            let form = "types=lyric&id=\(id)&song=\(id)&source=\(song.provider.q)&sign=\(song.signature.q)"
            return try await Line.parse(get(index, form: form)["lyric"].string)
        case .imported: return []
        }
    }
}
