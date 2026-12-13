/** What the app may store per finished game, and the rules for merging a copy that came from another phone. */

export const MAX_BATCH = 100;
export const MAX_PAYLOAD = 24_000;
export const MAX_PAGE = 200;
export const MAX_MATCHES_PER_USER = 20_000;

export interface MatchDoc {
  /** The game's start time in ms: the same game always has the same id, so a retry cannot duplicate it. */
  id: number;
  /** The game as the app encodes it. Empty for a deleted game (a tombstone, so the delete reaches other phones). */
  payload: string;
  /** When the phone last changed this game; the newest change wins. */
  updated: number;
  deleted: boolean;
}

/** Returns the games in [raw] that are well-formed; throws on anything else so a broken client is told, not ignored. */
export function parseBatch(raw: unknown): MatchDoc[] {
  if (!Array.isArray(raw) || raw.length === 0 || raw.length > MAX_BATCH) throw new Error("bad-batch");
  return raw.map((m) => {
    const o = m as Partial<MatchDoc> | null;
    if (!o || typeof o !== "object") throw new Error("bad-match");
    const { id, payload, updated, deleted } = o;
    if (typeof id !== "number" || !Number.isSafeInteger(id) || id <= 0) throw new Error("bad-id");
    if (typeof updated !== "number" || !Number.isSafeInteger(updated) || updated <= 0) throw new Error("bad-updated");
    if (typeof deleted !== "boolean") throw new Error("bad-deleted");
    if (typeof payload !== "string" || payload.length > MAX_PAYLOAD) throw new Error("bad-payload");
    if (!deleted && payload.length === 0) throw new Error("bad-payload");
    return { id, payload: deleted ? "" : payload, updated, deleted };
  });
}

/** Whether a game arriving from the phone should replace the stored copy: only when it is a newer change. */
export function shouldReplace(stored: { updated?: number } | undefined, incoming: MatchDoc): boolean {
  return stored === undefined || typeof stored.updated !== "number" || incoming.updated > stored.updated;
}

/** A cursor the app sends back: the last server time it has seen. Anything odd means "from the start". */
export function parseCursor(raw: unknown): number {
  return typeof raw === "number" && Number.isSafeInteger(raw) && raw > 0 ? raw : 0;
}
