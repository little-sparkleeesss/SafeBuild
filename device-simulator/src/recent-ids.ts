export class RecentRequestIdCache {
  private readonly ids = new Set<string>();

  constructor(private readonly capacity: number = 256) {
    if (!Number.isInteger(capacity) || capacity <= 0) {
      throw new Error('capacity 必须为正整数');
    }
  }

  has(requestId: string): boolean {
    return this.ids.has(requestId);
  }

  remember(requestId: string): void {
    if (this.ids.has(requestId)) {
      return;
    }
    this.ids.add(requestId);
    if (this.ids.size > this.capacity) {
      const oldest = this.ids.values().next().value;
      if (oldest !== undefined) {
        this.ids.delete(oldest);
      }
    }
  }

  get size(): number {
    return this.ids.size;
  }

  clear(): void {
    this.ids.clear();
  }
}
