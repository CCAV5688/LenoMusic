export enum Mode { ORDER, SHUFFLE, LOOP, ONE }

export class PlayOrder {
  private size: number = 0
  private index: number = 0
  private mode: Mode = Mode.ORDER
  private history: number[] = []
  private forward: number[] = []
  private bag: number[] = []

  reset(size: number, index: number, mode: Mode): void {
    this.size = size
    this.index = index
    this.mode = mode
    this.history = []
    this.forward = []
    this.bag = []
    if (mode === Mode.SHUFFLE) this.refill(false)
  }

  private refill(all: boolean): void {
    for (let i = 0; i < this.size; i++) if (all || i !== this.index) this.bag.push(i)
    for (let i = this.bag.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      const temp = this.bag[i]
      this.bag[i] = this.bag[j]
      this.bag[j] = temp
    }
    if (all && this.bag[this.size - 1] === this.index) {
      this.bag[this.size - 1] = this.bag[0]
      this.bag[0] = this.index
    }
  }

  move(step: number): number {
    if (!this.size) return -1
    if (this.mode === Mode.SHUFFLE && this.size > 1) {
      if (step < 0) {
        if (!this.history.length) return this.index
        this.forward.push(this.index)
        this.index = this.history.pop()!
      } else {
        if (this.history.length >= this.size) this.history.shift()
        this.history.push(this.index)
        if (this.forward.length) this.index = this.forward.pop()!
        else {
          if (!this.bag.length) this.refill(true)
          this.index = this.bag.pop()!
        }
      }
    } else {
      if (!step && this.mode === Mode.ORDER && this.index === this.size - 1) return -1
      if (!step && this.mode === Mode.ONE) return this.index
      this.index = (this.index + (step < 0 ? -1 : 1) + this.size) % this.size
    }
    return this.index
  }
}
