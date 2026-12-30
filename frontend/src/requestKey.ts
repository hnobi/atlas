import { useRef } from 'react'

/** Keeps one key per distinct request, so repeating it after silence cannot do it twice. */
export function useRequestKey() {
  const last = useRef({ request: '', key: '' })
  return {
    of: (request: string) => {
      if (last.current.request !== request) last.current = { request, key: crypto.randomUUID() }
      return last.current.key
    },
    done: () => (last.current = { request: '', key: '' }),
  }
}
