let lockCount = 0

export function lockBodyScroll(): void {
  lockCount += 1
  if (lockCount === 1) {
    document.body.classList.add('is-locked')
  }
}

export function unlockBodyScroll(): void {
  if (lockCount <= 0) return
  lockCount -= 1
  if (lockCount === 0) {
    document.body.classList.remove('is-locked')
  }
}
