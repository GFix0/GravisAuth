"""Typed errors the daemon turns into JSON error objects."""

from __future__ import annotations


class ActionError(RuntimeError):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code

    def __str__(self) -> str:
        return super().__str__()


def invalid(message: str) -> ActionError:
    return ActionError("invalid", message)


def unavailable(message: str) -> ActionError:
    return ActionError("unavailable", message)


def failed(message: str) -> ActionError:
    return ActionError("failed", message)


def not_found(message: str) -> ActionError:
    return ActionError("not_found", message)


def busy(message: str = "another action is already running") -> ActionError:
    return ActionError("busy", message)
