#!/usr/bin/env python3
"""Check that every TypeScript FinanceCommand routes in Kotlin and is invoked by the SQLCipher proof."""

from __future__ import annotations

import re
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
BOOK_TYPES = ROOT / "mobile/src/domain/book.ts"
BOOK_COMMANDS = ROOT / "mobile/src/domain/bookCommands.ts"
KOTLIN_SERVICE = ROOT / "android-kotlin/app/src/main/java/br/com/myfinance/kotlin/commands/BookCommandService.kt"
KOTLIN_VAULT = ROOT / "android-kotlin/app/src/main/java/br/com/myfinance/kotlin/vault/VaultService.kt"
KOTLIN_PROOF = ROOT / "android-kotlin/app/src/debug/java/br/com/myfinance/kotlin/CipherProofActivity.kt"
MOBILE_TESTS = ROOT / "mobile/tests"

KOTLIN_METHODS = {
    "save-movement": "saveMovement",
    "save-movement-series": "saveMovementSeries",
    "import-movements": "importMovements",
    "save-account": "saveAccount",
    "save-category": "saveCategory",
    "save-project": "saveProject",
    "close-project": "closeProject",
    "save-card": "saveCard",
    "create-operation": "createOperation",
    "edit-operation": "editOperation",
    "revise-operation": "reviseOperation",
    "confirm-operation": "confirmOperation",
    "correct-settlement": "correctSettlement",
    "promote-movement": "promoteMovement",
    "settle": "settlePayment",
    "pay-invoice": "payInvoice",
    "reschedule": "rescheduleObligation",
    "waive": "waiveObligations",
    "request-refund": "requestRefund",
    "receive-refund": "receiveRefund",
    "cancel-refund": "cancelRefund",
    "transfer": "recordTransfer",
    "save-reserve": "saveReserve",
    "save-plan": "saveAcquisitionPlan",
    "convert-plan": "convertPlan",
    "save-budget": "saveBudget",
    "save-recurrence": "saveRecurrenceRule",
    "revise-recurrence": "reviseRecurrence",
    "recurrence-exception": "saveRecurrenceException",
    "materialize-occurrence": "materializeRecurrenceOccurrence",
    "cancel-recurrence": "cancelRecurrence",
    "complete-recurrence": "completeRecurrence",
    "save-stock-item": "saveStockItem",
    "purchase-stock": "purchaseStock",
    "consume-stock": "consumeStock",
    "save-production-cost": "saveProductionCost",
    "save-asset": "saveInvestmentAsset",
    "trade": "recordInvestmentTrade",
    "save-investment-dividend": "saveInvestmentDividend",
    "save-tool": "saveTool",
    "tool-use": "recordToolUse",
    "set-cushion": "setCushion",
    "set-profile-name": "setProfileName",
    "set-preferences": "setPreferences",
}


def declared_methods(source: str) -> set[str]:
    return set(re.findall(r"^\s*(?:public\s+|internal\s+)?fun\s+(\w+)\s*\(", source, re.MULTILINE))


def proof_command_receivers(source: str) -> set[str]:
    service_receivers = set(re.findall(
        r"\b(?:val|var)\s+(\w+)\s*(?::\s*BookCommandService)?\s*=\s*BookCommandService\s*\(",
        source,
    ))
    session_receivers = set(re.findall(
        r"\b(?:val|var)\s+(\w+)\s*=\s*[\w.]+\.(?:createProfile|createProfileFromBackup|unlock|unlockFromBiometricPayload)\s*\(",
        source,
    ))
    return service_receivers | session_receivers


def main() -> int:
    type_source = BOOK_TYPES.read_text(encoding="utf-8")
    command_source = BOOK_COMMANDS.read_text(encoding="utf-8")
    service_source = KOTLIN_SERVICE.read_text(encoding="utf-8")
    vault_source = KOTLIN_VAULT.read_text(encoding="utf-8")
    proof_source = KOTLIN_PROOF.read_text(encoding="utf-8")
    test_source = "\n".join(
        path.read_text(encoding="utf-8")
        for path in sorted((*MOBILE_TESTS.rglob("*.ts"), *MOBILE_TESTS.rglob("*.tsx")))
    )

    try:
        union = type_source.split("export type FinanceCommand =", 1)[1].split("export interface CommandContext", 1)[0]
        session = vault_source.split("inner class VaultSession", 1)[1].split("\n    companion object", 1)[0]
    except IndexError:
        print("Could not locate FinanceCommand or VaultSession declarations.", file=sys.stderr)
        return 1

    kinds = re.findall(r"kind:\s*'([^']+)'", union)
    if len(kinds) != len(set(kinds)):
        print("FinanceCommand contains duplicate kind declarations.", file=sys.stderr)
        return 1

    typescript_cases = set(re.findall(r"case\s+'([^']+)'\s*:", command_source))
    service_methods = declared_methods(service_source)
    session_methods = declared_methods(session)
    proof_receivers = proof_command_receivers(proof_source)
    proof_calls = {
        method
        for receiver in proof_receivers
        for method in re.findall(rf"\b{re.escape(receiver)}\s*\.\s*(\w+)\s*\(", proof_source)
    }
    missing_typescript_tests = sorted(
        kind for kind in kinds
        if not re.search(rf"\bkind\s*:\s*['\"]{re.escape(kind)}['\"]", test_source)
    )
    missing_proof = sorted(
        kind for kind in kinds if KOTLIN_METHODS.get(kind) not in proof_calls
    )

    missing_map = sorted(set(kinds) - set(KOTLIN_METHODS))
    extra_map = sorted(set(KOTLIN_METHODS) - set(kinds))
    missing_typescript = sorted(set(kinds) - typescript_cases)
    missing_service = sorted(kind for kind in kinds if KOTLIN_METHODS.get(kind) not in service_methods)
    missing_session = sorted(kind for kind in kinds if KOTLIN_METHODS.get(kind) not in session_methods)

    problems = []
    for label, missing in (
        ("Kotlin mapping", missing_map),
        ("stale Kotlin mapping", extra_map),
        ("TypeScript dispatch", missing_typescript),
        ("TypeScript test command reference", missing_typescript_tests),
        ("BookCommandService", missing_service),
        ("VaultSession", missing_session),
        ("SQLCipher proof call on a service/session instance", missing_proof),
    ):
        if missing:
            problems.append(f"{label}: {', '.join(missing)}")

    if problems:
        print("FinanceCommand surface mismatch:\n- " + "\n- ".join(problems), file=sys.stderr)
        return 1

    print(f"{len(kinds)} FinanceCommand kinds route through TypeScript and Kotlin service/session APIs.")
    print(f"All {len(kinds)} command kinds appear in TypeScript test sources.")
    print(f"{len(proof_receivers)} typed SQLCipher proof service/session instances call all {len(kinds)} mapped methods.")
    print("This checks routing, test-source references and receiver-bound calls; each test's assertions and end-to-end behavior still require review.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
