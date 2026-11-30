"""Simple numbered-menu TUI for NOC database helper tools."""

from __future__ import annotations

import argparse
import sys
import termios
import tty
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from rich.console import Console
from rich.panel import Panel
from rich.progress import BarColumn, Progress, SpinnerColumn, TextColumn

from actions.demo import run_demo_reset, run_live_demo
from actions.reseed import run_reseed
from config import DEFAULT_GML_PATH, TIER_B_PROFILE, DbSettings, DemoSettings


@dataclass(frozen=True)
class MenuOption:
    key: str
    label: str
    handler: Callable[[Console, DbSettings], None]


def _read_key(console: Console, prompt: str) -> str:
    """Read a single keypress in an interactive TTY, falling back to line input."""
    console.print(prompt, end="")
    if not sys.stdin.isatty():
        return sys.stdin.readline().strip().lower()

    fd = sys.stdin.fileno()
    old_settings = termios.tcgetattr(fd)
    try:
        tty.setraw(fd)
        ch = sys.stdin.read(1)
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, old_settings)
    console.print(ch)
    return ch.strip().lower()


def _action_reseed(console: Console, settings: DbSettings) -> None:
    console.print()
    with Progress(
        SpinnerColumn(),
        TextColumn("[bold cyan]{task.description}"),
        BarColumn(),
        TextColumn("{task.completed}/{task.total}"),
        console=console,
    ) as progress:
        task_id = progress.add_task("Starting reseed...", total=100)

        stage_weights: dict[str, tuple[int, int]] = {
            "neo4j_devices": (0, 15),
            "neo4j_links": (15, 30),
            "neo4j_services": (30, 35),
            "neo4j_dependencies": (35, 40),
            "pg_snapshots": (40, 100),
        }

        def on_log(msg: str) -> None:
            progress.console.print(f"  [dim]{msg}[/dim]")

        def on_progress(stage: str, done: int, total: int) -> None:
            start_pct, end_pct = stage_weights.get(stage, (0, 100))
            frac = min(1.0, done / max(total, 1))
            pct = int(start_pct + (end_pct - start_pct) * frac)
            progress.update(task_id, completed=pct, description=f"{stage} ({done:,}/{total:,})")

        try:
            result = run_reseed(
                settings=settings,
                profile=TIER_B_PROFILE,
                seed=42,
                backbone="synthetic",
                log_cb=on_log,
                progress_cb=on_progress,
            )
            progress.update(task_id, completed=100, description="Done")
            console.print(
                f"\n[bold green]Completed in {result.elapsed_seconds:.2f}s[/bold green] — "
                f"{result.neo4j_counts['devices']} devices, "
                f"{result.neo4j_counts['links']} links, "
                f"{result.neo4j_counts['services']} services, "
                f"{result.snapshots:,} snapshots.\n"
            )
        except Exception as exc:
            console.print(f"\n[bold red]Error:[/bold red] {exc}\n")


def _action_demo(console: Console, _settings: DbSettings) -> None:
    console.print()
    demo_settings = DemoSettings.from_env()
    console.print(
        f"[bold cyan]Starting live incident demo[/bold cyan] "
        f"[dim](server={demo_settings.server_url}, rabbitmq={demo_settings.rmq_host}:{demo_settings.rmq_port})[/dim]"
    )

    def on_log(msg: str) -> None:
        console.print(f"  {msg}")

    try:
        result = run_live_demo(settings=demo_settings, log_cb=on_log)
        console.print(
            f"\n[bold green]Demo cascade delivered in {result.elapsed_seconds:.2f}s[/bold green] — "
            f"Incident [bold]{result.incident_id}[/bold] on {result.primary_device} "
            f"(link {result.link_id}, peer {result.upstream_device}, {result.messages_published} MQ events).\n"
        )
    except Exception as exc:
        console.print(f"\n[bold red]Error:[/bold red] {exc}\n")


def _action_reset_demo(console: Console, _settings: DbSettings) -> None:
    console.print()
    demo_settings = DemoSettings.from_env()
    console.print(
        f"[bold cyan]Resetting demo state[/bold cyan] "
        f"[dim](server={demo_settings.server_url}, rabbitmq={demo_settings.rmq_host}:{demo_settings.rmq_port})[/dim]"
    )

    def on_log(msg: str) -> None:
        console.print(f"  {msg}")

    try:
        result = run_demo_reset(settings=demo_settings, log_cb=on_log)
        console.print(
            f"\n[bold green]Demo reset published[/bold green] — "
            f"{len(result.resolved_incidents)} incident(s) resolved, "
            f"{len(result.restored_links)} link(s) UP, "
            f"{len(result.restored_devices)} device(s) ACTIVE.\n"
        )
    except Exception as exc:
        console.print(f"\n[bold red]Error:[/bold red] {exc}\n")


MENU_OPTIONS: list[MenuOption] = [
    MenuOption("1", "Reseed Database (Clear & Seed)", _action_reseed),
    MenuOption("2", "Start Live Incident Demo (Staged Fiber Cut)", _action_demo),
    MenuOption("3", "Reset Demo State (Restore 100% Healthy)", _action_reset_demo),
]


def run_tui() -> int:
    console = Console()
    settings = DbSettings.from_env()
    option_map = {opt.key: opt for opt in MENU_OPTIONS}

    while True:
        console.clear()
        console.print(
            Panel.fit(
                f"[bold]NOC Helper TUI[/bold]  [dim]({TIER_B_PROFILE.name}: {TIER_B_PROFILE.total_devices} devices)[/dim]\n"
                f"Postgres: [cyan]{settings.pg_host}:{settings.pg_port}/{settings.pg_dbname}[/cyan]\n"
                f"Neo4j:    [cyan]{settings.neo4j_uri}[/cyan]",
                border_style="blue",
            )
        )
        console.print()
        for opt in MENU_OPTIONS:
            console.print(f"  [bold yellow]\\[{opt.key}][/bold yellow] {opt.label}")
        console.print("  [bold yellow]\\[q][/bold yellow] Quit\n")

        valid_keys = ", ".join([opt.key for opt in MENU_OPTIONS] + ["q"])
        choice = _read_key(console, f"Select option ({valid_keys}): ")
        if choice in ("q", "0", "\x03"):
            return 0

        selected = option_map.get(choice)
        if not selected:
            console.print(f"[red]Invalid selection: {choice!r}[/red]")
        else:
            selected.handler(console, settings)

        if sys.stdin.isatty():
            _read_key(console, "[dim]Press any key to return to menu...[/dim]")


def main() -> int:
    parser = argparse.ArgumentParser(description="NOC Helper TUI")
    parser.add_argument("--reseed", action="store_true", help="Run clear & Tier B seed headlessly and exit.")
    parser.add_argument("--demo", action="store_true", help="Trigger staged live incident demo via RabbitMQ and exit.")
    parser.add_argument("--reset-demo", action="store_true", help="Resolve active demo incidents and restore healthy state.")
    parser.add_argument("--backbone", choices=("synthetic", "gml"), default="synthetic")
    parser.add_argument("--gml-path", type=Path, default=DEFAULT_GML_PATH)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--site", type=str, default="POP-HN-01", help="Preferred POP site for live demo target.")
    parser.add_argument("--step-delay", type=float, default=3.0, help="Delay in seconds between demo stages.")
    parser.add_argument("--server-url", type=str, default=None, help="Override NOC backend base URL.")
    args = parser.parse_args()

    if args.reseed:
        run_reseed(
            profile=TIER_B_PROFILE,
            seed=args.seed,
            backbone=args.backbone,
            gml_path=args.gml_path,
            log_cb=print,
        )
        return 0

    if args.demo:
        demo_settings = DemoSettings.from_env(server_url_override=args.server_url)
        run_live_demo(
            settings=demo_settings,
            preferred_site=args.site,
            step_delay=args.step_delay,
            log_cb=print,
        )
        return 0

    if args.reset_demo:
        demo_settings = DemoSettings.from_env(server_url_override=args.server_url)
        run_demo_reset(
            settings=demo_settings,
            log_cb=print,
        )
        return 0

    return run_tui()


if __name__ == "__main__":
    raise SystemExit(main())
