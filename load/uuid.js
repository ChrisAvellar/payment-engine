import crypto from 'k6/crypto';

export function uuidv4() {
  const h = [...new Uint8Array(crypto.randomBytes(16))].map((b) => b.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
