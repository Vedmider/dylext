import { charge } from './billing';
export function complete(): number { return charge(100); }
