import type { BlobStore } from '../types/api';

export interface Disk {
  capacity: number;
  available: number;
  /** Share in use, by whatever is on the disk, from 0 to 100. */
  usedPercent: number;
  stores: string[];
}

export type DiskLevel = 'ok' | 'warning' | 'critical';

/**
 * The disks behind the blob stores. A standard installation has a dozen stores on one disk, and
 * it is the disk that gets full. The server measures one store after the other, so the free
 * space on the same disk can differ a little.
 */
export function disksOf(stores: BlobStore[]): Disk[] {
  const disks: Disk[] = [];
  for (const store of stores) {
    const { capacityInBytes: capacity, availableSpaceInBytes: available } = store;
    if (!capacity || available == null) continue;
    const known = disks.find(
      (disk) => disk.capacity === capacity && Math.abs(disk.available - available) < capacity / 1000,
    );
    if (known) {
      known.stores.push(store.name);
    } else {
      disks.push({ capacity, available, usedPercent: usedPercent(capacity, available), stores: [store.name] });
    }
  }
  return disks;
}

export function usedPercent(capacity: number, available: number): number {
  return Math.min(100, Math.max(0, Math.round((1 - available / capacity) * 100)));
}

const GIGABYTE = 1024 ** 3;

export function levelOf(disk: Pick<Disk, 'available' | 'usedPercent'>): DiskLevel {
  if (disk.usedPercent >= 97 || disk.available < GIGABYTE) return 'critical';
  return disk.usedPercent >= 90 ? 'warning' : 'ok';
}
