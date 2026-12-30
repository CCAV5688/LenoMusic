export interface Song {
  source: string
  key: string
  id: string
  name: string
  artist: string
  seconds: number
  cover: string
  file?: string
}
export interface Playlist { name: string; songs: Song[] }
export interface AudioFile { track: Song; url: string }
export interface Line { time: number; text: string }
export function resolve(item: Song, rejected: string[]): Promise<AudioFile>
export function search(source: string, term: string): Promise<Song[]>
export function daily(): Promise<Song[]>
export function lyrics(item: Song): Promise<Line[]>
export function readList(input: string): Promise<Playlist>
