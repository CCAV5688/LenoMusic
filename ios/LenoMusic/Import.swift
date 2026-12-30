import Foundation

extension Catalog {
    static func playlist(_ input: String, filename: String? = nil) async throws -> Playlist {
        let text = input.replacingOccurrences(of: "\u{feff}", with: "").trim
        var result: Playlist
        if filename == nil, !text.hasPrefix("["), !text.hasPrefix("{"), !text.contains("#EXTINF"),
           let link = text.match(#"(https?://[^\s，。！）)<>《》]+)"#),
           let url = URL(string: link.replacingOccurrences(of: "&amp;", with: "&").secure) {
            result = try await online(url)
        } else {
            result = Playlist(title: filename ?? "导入的歌单", tracks: try parse(text))
        }
        result.tracks = result.tracks.unique
        guard !result.tracks.isEmpty else { throw URLError(.cannotParseResponse) }
        return result
    }

    static func online(_ url: URL, follow: Bool = true) async throws -> Playlist {
        let link = url.absoluteString
        let host = url.host?.lowercased() ?? ""
        func domain(_ name: String) -> Bool { host == name || host.hasSuffix("." + name) }
        if domain("y.qq.com"), let id = link.match(#"(?:/playlist/|[?&](?:disstid|id|tid)=)(\d+)"#) {
            let list = try await get("https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&disstid=\(id)&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq.json")["cdlist"].first
            return Playlist(title: list["dissname"].string, tracks: list["songlist"].rows.map { track($0, .qq) })
        }
        if domain("music.163.com"), let id = link.match(#"(?:/playlist/|[?&]id=)(\d+)"#) {
            return try await chart(id)
        }
        if domain("kugou.com"), let id = link.match(#"(?:/special/single/|/plist/list/|[?&]specialid=)(\d+)"#) {
            return try await paged(id, kuwo: false)
        }
        if domain("kuwo.cn"), let id = link.match(#"(?:/playlist_detail/|/playlist/|[?&]pid=)(\d+)"#) {
            return try await paged(id, kuwo: true)
        }
        if host == "music.apple.com", let id = link.match(#"/(pl\.[a-zA-Z0-9_-]+)"#),
           let country = link.match(#"apple\.com/([a-z]{2})/"#) {
            let html = String(decoding: try await data("https://music.apple.com/\(country)/playlist/a/\(id)"), as: UTF8.self)
            let json = html.match(#"<script[^>]*id="serialized-server-data"[^>]*>(.*?)</script>"#) ?? ""
            let sections = try Node(data: Data(json.utf8))["data"].first["data"]["sections"].rows
            var list = Playlist(title: "Apple Music")
            for section in sections where section["id"].string.contains(id) {
                if section["id"].string.hasPrefix("playlist-detail-header") { list.title = section["items"].first["title"].string }
                if section["id"].string.hasPrefix("track-list - ") {
                    list.tracks += section["items"].rows.map { .imported($0["title"].string, $0["artistName"].string, $0["duration"].int / 1000) }
                }
            }
            return list
        }
        if host == "open.spotify.com", let id = link.match(#"/playlist/([a-zA-Z0-9]+)"#) {
            let html = String(decoding: try await data("https://open.spotify.com/embed/playlist/" + id), as: UTF8.self)
            let json = html.match(#"<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>"#) ?? ""
            let entity = try Node(data: Data(json.utf8))["props"]["pageProps"]["state"]["data"]["entity"]
            let tracks = entity["trackList"].rows.map { Track.imported($0["title"].string, $0["subtitle"].string, $0["duration"].int / 1000) }
            return Playlist(title: entity["title"].string, tracks: tracks)
        }
        if domain("youtube.com") || host == "youtu.be", let id = link.match(#"[?&]list=([a-zA-Z0-9_-]+)"#) {
            let html = String(decoding: try await data("https://www.youtube.com/playlist?list=" + id), as: UTF8.self)
            let json = html.match(#"var ytInitialData = (\{.*?\});\s*</script>"#) ?? ""
            let node = try Node(data: Data(json.utf8))
            let tab = node["contents"]["twoColumnBrowseResultsRenderer"]["tabs"].first["tabRenderer"]["content"]
            var rows = tab["sectionListRenderer"]["contents"].first["itemSectionRenderer"]["contents"].rows
            if let old = rows.first?["playlistVideoListRenderer"]["contents"].rows, !old.isEmpty { rows = old }
            let tracks = rows.map { row -> Track in
                let old = row["playlistVideoRenderer"]
                let meta = row["lockupViewModel"]["metadata"]["lockupMetadataViewModel"]
                let title = old["title"]["runs"].first["text"].string.or(meta["title"]["content"].string)
                let by = meta["metadata"]["contentMetadataViewModel"]["metadataRows"].first["metadataParts"].first["text"]["content"].string
                let artist = old["shortBylineText"]["runs"].first["text"].string.or(by)
                return .imported(title.replacingOccurrences(of: #"(?i)\s*\(official (?:music )?(?:audio|video)\)$"#, with: "", options: .regularExpression),
                                 artist.replacingOccurrences(of: " - Topic", with: ""))
            }
            return Playlist(title: node["metadata"]["playlistMetadataRenderer"]["title"].string, tracks: tracks)
        }
        if follow && ["y.qq.com","music.163.com","163cn.tv","kuwo.cn","kugou.com"].contains(where: domain) {
            let (_, response) = try await URLSession.shared.data(for: request(link))
            if let next = response.url, next != url { return try await online(next, follow: false) }
        }
        throw URLError(.unsupportedURL)
    }

    static func chart(_ id: String) async throws -> Playlist {
        let list = try await get(net + "api/playlist/detail?id=" + id)["result"]
        var songs = list["tracks"].rows.map { track($0, .net) }.unique
        let ids = list["trackIds"].rows.map { $0["id"].string }.filter { !$0.isEmpty }
        if !ids.isEmpty {
            var known = Dictionary(uniqueKeysWithValues: songs.map { ($0.key, $0) })
            let missing = ids.filter { known[$0] == nil }.compactMap { Int64($0) }
            for i in stride(from: 0, to: missing.count, by: 100) {
                let body = try JSONSerialization.data(withJSONObject: missing.dropFirst(i).prefix(100).map { ["id": $0] })
                let rows = try await get(net + "api/v3/song/detail?c=" + String(decoding: body, as: UTF8.self).q)["songs"].rows
                for row in rows { let s = track(row, .net); known[s.key] = s }
            }
            songs = ids.compactMap { known[$0] }
        }
        return Playlist(title: list["name"].string, tracks: songs)
    }

    static func paged(_ id: String, kuwo: Bool) async throws -> Playlist {
        var list = Playlist(title: kuwo ? "酷我歌单" : "酷狗歌单")
        for page in 0..<100 {
            let path = kuwo
                ? "https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=\(id)&pn=\(page)&rn=50&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=1&newver=1"
                : "https://mobiles.kugou.com/api/v3/special/song?specialid=\(id)&page=\(page+1)&pagesize=50"
            let root = try await get(path)
            let result = kuwo ? root : root["data"]
            let rows = result[kuwo ? "musiclist" : "info"].rows
            list.title = result[kuwo ? "title" : "specialname"].string.or(list.title)
            let before = list.tracks.count
            list.tracks = (list.tracks + rows.map { track($0, kuwo ? .kw : .kg) }).unique
            let count = result["total"].int
            if before == list.tracks.count || (count > 0 ? (page + 1) * 50 >= count : rows.count < 50) { break }
        }
        return list
    }

    static func fields(_ line: String, separator: Character) -> [String] {
        var result: [String] = [], field = "", quoted = false
        var i = line.startIndex
        while i < line.endIndex {
            let char = line[i]
            i = line.index(after: i)
            if char == "\"" {
                if quoted && i < line.endIndex && line[i] == "\"" { field.append(char); i = line.index(after: i) }
                else { quoted.toggle() }
            } else if !quoted && char == separator { result.append(field.trim); field = "" }
            else { field.append(char) }
        }
        return result + [field.trim]
    }

    static func parse(_ text: String) throws -> [Track] {
        if text.hasPrefix("[") || text.hasPrefix("{") {
            let root = try Node(data: Data(text.utf8))
            let rows = [root, root["tracks"], root["songs"], root["playlist"]["tracks"]].first { !$0.rows.isEmpty }?.rows ?? []
            return rows.map { row in
                let artist = row["artist"].string.or(row["ar"].names).or(row["artists"].names).or(row["singer"].string)
                return .imported(row["name"].string.or(row["title"].string).or(row.string), artist, row["seconds"].int)
            }
        }
        let lines = text.components(separatedBy: .newlines).map(\.trim).filter { !$0.isEmpty }
        guard let first = lines.first else { return [] }
        let m3u = text.contains("#EXTINF:")
        let separator: Character = first.contains("\t") ? "\t" : first.contains(";") ? ";" : ","
        let header = fields(first, separator: separator).map(\.normal)
        let title = header.firstIndex { ["trackname","name","title","歌名","歌曲名称","歌曲名"].contains($0) }
        let artist = header.firstIndex { ["artistname(s)","artist","artists","歌手","歌手名","歌手名称"].contains($0) }
        var songs: [Track] = []
        for line in lines.dropFirst(title == nil ? 0 : 1) {
            if m3u && !line.hasPrefix("#EXTINF:") { continue }
            if !m3u && line.hasPrefix("#") { continue }
            let cells = fields(line, separator: separator)
            if !m3u && cells.count > 1 && (title != nil || !line.contains(" - ")) {
                let t = title ?? 0, a = artist ?? 1
                if t < cells.count { songs.append(.imported(cells[t], a < cells.count && a != t ? cells[a] : "")) }
            } else {
                let name = m3u ? String(line.drop(while: { $0 != "," }).dropFirst()) : line
                let seconds = Int(line.match(#"EXTINF:(\d+)"#) ?? "") ?? 0
                if let split = name.range(of: " - ") {
                    songs.append(.imported(String(name[split.upperBound...]), String(name[..<split.lowerBound]), seconds))
                } else { songs.append(.imported(name, "", seconds)) }
            }
        }
        return songs
    }
}
