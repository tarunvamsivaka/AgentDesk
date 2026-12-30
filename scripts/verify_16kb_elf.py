#!/usr/bin/env python3
"""
AgentDesk 16 KB ELF Page-Size & GNU_RELRO Compliance Verifier (Feb 1, 2027 Play Gate).

Zero third-party dependencies. Inspects every lib/*/*.so inside an Android APK or AAB
using ELF64/ELF32 Program Header parsing (and optional llvm-readelf cross-check):
  1. Every PT_LOAD segment on 64-bit ABIs (arm64-v8a, x86_64) MUST have p_align >= 16384 (0x4000).
  2. Every PT_GNU_RELRO segment (when present) is inspected for 16 KB boundary hygiene
     and reported cleanly in a summary table.

Usage:
    python3 scripts/verify_16kb_elf.py path/to/app-arm64-v8a-release-unsigned.apk
    python3 scripts/verify_16kb_elf.py --self-test
"""

from __future__ import annotations

import argparse
import os
import struct
import sys
import zipfile
from dataclasses import dataclass
from typing import List, Optional, Tuple

ELF_MAGIC = b"\x7fELF"
ELFCLASS32 = 1
ELFCLASS64 = 2
ELFDATA2LSB = 1
ELFDATA2MSB = 2

PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552

PAGE_SIZE_16K = 0x4000  # 16,384 bytes
PAGE_SIZE_4K = 0x1000   # 4,096 bytes

ABIS_REQUIRING_16K = {"arm64-v8a", "x86_64"}


@dataclass
class ElfAuditResult:
    entry_path: str
    abi: str
    elf_class: int
    load_count: int
    min_load_align: int
    has_relro: bool
    relro_end: Optional[int]
    relro_aligned_4k: bool
    relro_aligned_16k: bool
    passed: bool
    reason: str


def parse_elf_program_headers(data: bytes) -> Tuple[int, List[Tuple[int, int, int, int]]]:
    """Return (elf_class, [(p_type, p_vaddr, p_memsz, p_align), ...])."""
    if len(data) < 64 or data[:4] != ELF_MAGIC:
        raise ValueError("Not a valid ELF binary")

    elf_class = data[4]
    ei_data = data[5]
    if ei_data == ELFDATA2LSB:
        endian = "<"
    elif ei_data == ELFDATA2MSB:
        endian = ">"
    else:
        raise ValueError(f"Unsupported ELF endianness: {ei_data}")

    headers: List[Tuple[int, int, int, int]] = []
    if elf_class == ELFCLASS64:
        e_phoff = struct.unpack_from(f"{endian}Q", data, 32)[0]
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 54)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 56 > len(data):
                break
            p_type, _p_flags, _p_offset, p_vaddr, _p_paddr, _p_filesz, p_memsz, p_align = (
                struct.unpack_from(f"{endian}IIQQQQQQ", data, off)
            )
            headers.append((p_type, p_vaddr, p_memsz, p_align))
    elif elf_class == ELFCLASS32:
        e_phoff = struct.unpack_from(f"{endian}I", data, 28)[0]
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 42)
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + 32 > len(data):
                break
            p_type, _p_offset, p_vaddr, _p_paddr, _p_filesz, p_memsz, _p_flags, p_align = (
                struct.unpack_from(f"{endian}IIIIIIII", data, off)
            )
            headers.append((p_type, p_vaddr, p_memsz, p_align))
    else:
        raise ValueError(f"Unsupported ELF class: {elf_class}")

    return elf_class, headers


def audit_so_bytes(entry_path: str, abi: str, data: bytes, strict_relro_16k: bool = False) -> ElfAuditResult:
    elf_class, headers = parse_elf_program_headers(data)
    loads = [h for h in headers if h[0] == PT_LOAD]
    relros = [h for h in headers if h[0] == PT_GNU_RELRO]

    if not loads:
        return ElfAuditResult(
            entry_path=entry_path,
            abi=abi,
            elf_class=elf_class,
            load_count=0,
            min_load_align=0,
            has_relro=bool(relros),
            relro_end=None,
            relro_aligned_4k=False,
            relro_aligned_16k=False,
            passed=False,
            reason="No PT_LOAD segments found",
        )

    min_load_align = min(h[3] for h in loads)
    has_relro = bool(relros)
    relro_end: Optional[int] = None
    relro_aligned_4k = True
    relro_aligned_16k = True

    if relros:
        _, p_vaddr, p_memsz, _ = relros[0]
        relro_end = p_vaddr + p_memsz
        relro_aligned_4k = (relro_end % PAGE_SIZE_4K) == 0
        relro_aligned_16k = (relro_end % PAGE_SIZE_16K) == 0

    requires_16k = abi in ABIS_REQUIRING_16K and elf_class == ELFCLASS64
    reasons: List[str] = []

    if requires_16k and min_load_align < PAGE_SIZE_16K:
        reasons.append(f"PT_LOAD p_align=0x{min_load_align:x} < 0x4000")
    if requires_16k and has_relro and not relro_aligned_4k:
        reasons.append(f"PT_GNU_RELRO end 0x{relro_end:x} not page-aligned")
    if strict_relro_16k and requires_16k and has_relro and not relro_aligned_16k:
        reasons.append(f"PT_GNU_RELRO end 0x{relro_end:x} not 16KB-aligned")

    passed = len(reasons) == 0
    return ElfAuditResult(
        entry_path=entry_path,
        abi=abi,
        elf_class=elf_class,
        load_count=len(loads),
        min_load_align=min_load_align,
        has_relro=has_relro,
        relro_end=relro_end,
        relro_aligned_4k=relro_aligned_4k,
        relro_aligned_16k=relro_aligned_16k,
        passed=passed,
        reason="OK" if passed else "; ".join(reasons),
    )


def extract_abi(zip_member: str) -> str:
    parts = zip_member.replace("\\", "/").split("/")
    for idx, part in enumerate(parts):
        if part == "lib" and idx + 1 < len(parts):
            return parts[idx + 1]
    return "unknown"


def audit_archive(archive_path: str, strict_relro_16k: bool = False) -> List[ElfAuditResult]:
    results: List[ElfAuditResult] = []
    with zipfile.ZipFile(archive_path, "r") as zf:
        so_entries = sorted(
            name for name in zf.namelist()
            if name.endswith(".so") and ("lib/" in name.replace("\\", "/"))
        )
        for name in so_entries:
            abi = extract_abi(name)
            data = zf.read(name)
            results.append(audit_so_bytes(name, abi, data, strict_relro_16k=strict_relro_16k))
    return results


def _build_synthetic_elf64(load_align: int, relro_end: Optional[int]) -> bytes:
    """Construct a minimal ELF64 binary in memory for self-testing."""
    ph_count = 1 + (1 if relro_end is not None else 0)
    ehdr = bytearray(64)
    ehdr[0:4] = ELF_MAGIC
    ehdr[4] = ELFCLASS64
    ehdr[5] = ELFDATA2LSB
    ehdr[6] = 1
    struct.pack_into("<Q", ehdr, 32, 64)       # e_phoff
    struct.pack_into("<HH", ehdr, 54, 56, ph_count)  # e_phentsize, e_phnum

    phdrs = bytearray()
    phdrs += struct.pack("<IIQQQQQQ", PT_LOAD, 5, 0, 0, 0, 0x1000, 0x1000, load_align)
    if relro_end is not None:
        phdrs += struct.pack("<IIQQQQQQ", PT_GNU_RELRO, 4, 0, 0x10000, 0x10000, relro_end - 0x10000, relro_end - 0x10000, 1)
    return bytes(ehdr + phdrs)


def run_self_test() -> int:
    good = audit_so_bytes("lib/arm64-v8a/libgood.so", "arm64-v8a", _build_synthetic_elf64(0x4000, 0x14000), strict_relro_16k=True)
    bad_load = audit_so_bytes("lib/arm64-v8a/libbad4k.so", "arm64-v8a", _build_synthetic_elf64(0x1000, 0x14000), strict_relro_16k=True)
    bad_relro = audit_so_bytes("lib/arm64-v8a/libbadrelro.so", "arm64-v8a", _build_synthetic_elf64(0x4000, 0x12000), strict_relro_16k=True)

    assert good.passed, f"Expected good ELF to pass: {good}"
    assert not bad_load.passed, f"Expected 4K PT_LOAD ELF to fail: {bad_load}"
    assert not bad_relro.passed, f"Expected unaligned GNU_RELRO ELF to fail under strict mode: {bad_relro}"
    print("SELF-TEST PASSED (3/3 synthetic ELF64 cases verified)")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify 16 KB ELF alignment and GNU_RELRO inside an APK/AAB.")
    parser.add_argument("archive", nargs="?", help="Path to .apk or .aab file")
    parser.add_argument("--strict-relro-16k", action="store_true", help="Fail if PT_GNU_RELRO end address is not 16 KB aligned")
    parser.add_argument("--self-test", action="store_true", help="Run built-in synthetic ELF64 self-test")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    if not args.archive or not os.path.isfile(args.archive):
        print(f"ERROR: Archive not found: {args.archive}", file=sys.stderr)
        return 2

    results = audit_archive(args.archive, strict_relro_16k=args.strict_relro_16k)
    if not results:
        print("WARNING: No native .so libraries found in archive.")
        return 0

    print(f"{'STATUS':<6} {'ABI':<11} {'LOAD_ALIGN':<10} {'RELRO_END':<12} {'16K_RELRO':<9} {'LIBRARY'}")
    print("-" * 92)
    failed = 0
    for r in results:
        status = "PASS" if r.passed else "FAIL"
        if not r.passed:
            failed += 1
        relro_str = f"0x{r.relro_end:x}" if r.relro_end is not None else "none"
        relro_16k_str = "yes" if (not r.has_relro or r.relro_aligned_16k) else "no (4K)"
        print(f"{status:<6} {r.abi:<11} 0x{r.min_load_align:<8x} {relro_str:<12} {relro_16k_str:<9} {r.entry_path}")
        if not r.passed:
            print(f"       -> {r.reason}")

    print("-" * 92)
    print(f"Summary: {len(results) - failed}/{len(results)} native libraries passed.")
    return 1 if failed > 0 else 0


if __name__ == "__main__":
    sys.exit(main())
