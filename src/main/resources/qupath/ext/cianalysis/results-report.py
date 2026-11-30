
"""Render one printable report from a CI Analysis loose-results manifest."""
import csv
from io import BytesIO
import json
import sys
import textwrap
from pathlib import Path

try:
    from reportlab.lib.colors import HexColor
    from reportlab.lib.pagesizes import A4
    from reportlab.lib.utils import ImageReader
    from reportlab.pdfbase import pdfmetrics
    from reportlab.pdfbase.ttfonts import TTFont
    from reportlab.pdfgen.canvas import Canvas
except ModuleNotFoundError as error:
    raise SystemExit("PDF reports need ReportLab in CI Analysis Python. Install with python -m pip install reportlab==4.4.10.") from error

GREEN = HexColor("#176d64")
INK = HexColor("#193432")
MUTED = HexColor("#45625f")
LINE = HexColor("#c8dcd7")
LIGHT = HexColor("#ecf6f2")
PAPER = HexColor("#ffffff")
PAGE_W, PAGE_H = A4
LEFT = 45
RIGHT = PAGE_W - LEFT
WIDTH = RIGHT - LEFT
BOTTOM = 55

def fonts():
    """Use DejaVu where available, with ReportLab's bundled fonts as a fallback."""
    import reportlab
    builtin = Path(reportlab.__file__).parent / "fonts"
    try:
        import matplotlib
        available = Path(matplotlib.get_data_path()) / "fonts" / "ttf"
    except ImportError:
        available = builtin
    names = [("Body", "DejaVuSans.ttf", "Vera.ttf"),
             ("Bold", "DejaVuSans-Bold.ttf", "VeraBd.ttf"),
             ("Code", "DejaVuSansMono.ttf", "Vera.ttf")]
    for alias, preferred, fallback in names:
        path = available / preferred
        pdfmetrics.registerFont(TTFont(alias, str(path if path.is_file() else builtin / fallback)))

def wrap(value, max_width, font, size):
    # M gives a conservative initial line length. Measure each candidate for
    # wide glyphs so that filenames, values and long unbroken identifiers fit.
    width = max(1, int(max_width / pdfmetrics.stringWidth("M", font, size)))
    wrapper = textwrap.TextWrapper(width=width, expand_tabs=True,
                                   replace_whitespace=False, drop_whitespace=False)
    for line in str(value).split("\n"):
        clean = "".join(character if character == "\t" or ord(character) >= 32 else " " for character in line)
        for part in wrapper.wrap(clean) or [""]:
            while pdfmetrics.stringWidth(part, font, size) > max_width and len(part) > 1:
                cut = len(part) - 1
                while cut > 1 and pdfmetrics.stringWidth(part[:cut], font, size) > max_width:
                    cut -= 1
                yield part[:cut]
                part = part[cut:]
            yield part

class Report:
    def __init__(self, target, workflow):
        self.pdf = Canvas(target, pagesize=A4, pageCompression=1)
        self.pdf.setTitle(workflow + " - CI Analysis results")
        self.pdf.setAuthor("CI Analysis for QuPath")
        self.workflow = workflow
        self.page = 0
        self.y = 0

    def draw(self, value, x, y, font="Body", size=10, color=INK):
        self.pdf.setFont(font, size)
        self.pdf.setFillColor(color)
        self.pdf.drawString(x, y, value)

    def next_page(self, section, title, note=""):
        if self.page:
            self.pdf.showPage()
        self.page += 1
        self.pdf.setFillColor(GREEN)
        self.pdf.rect(0, PAGE_H - 9, PAGE_W, 9, stroke=0, fill=1)
        self.draw(section.upper(), LEFT, PAGE_H - 42, "Bold", 9, GREEN)
        self.y = PAGE_H - 78
        for line in wrap(title, WIDTH, "Bold", 22):
            if self.y < PAGE_H - 178:
                self.draw("…", LEFT, self.y, "Bold", 22)
                self.y -= 26
                break
            self.draw(line, LEFT, self.y, "Bold", 22)
            self.y -= 27
        if note:
            for line in list(wrap(note, WIDTH, "Body", 9))[:3]:
                self.draw(line, LEFT, self.y, "Body", 9, MUTED)
                self.y -= 13
        self.y -= 9
        self.pdf.setStrokeColor(LINE)
        self.pdf.line(LEFT, self.y, RIGHT, self.y)
        self.pdf.line(LEFT, 43, RIGHT, 43)
        self.draw("CI Analysis  /  QuPath", LEFT, 29, "Body", 8, MUTED)
        self.pdf.setFont("Body", 8)
        self.pdf.drawRightString(RIGHT, 29, f"{self.page:02d}")
        self.y -= 24

    def cover(self, analyses):
        self.next_page("Workflow results", self.workflow, "Script output exported from CI Workflow")
        for item in analyses:
            if self.y < BOTTOM + 45:
                self.next_page("Workflow results", self.workflow, "Connected analysis steps")
            count = len(item["items"])
            summary = f'{count} result item{"s" if count != 1 else ""}'
            if "text" in item:
                summary += "  /  Console text"
            self.draw(item["step"], LEFT, self.y, "Bold", 13)
            self.y -= 17
            stamp = item.get("started", "")[:19].replace("T", " ")
            self.draw(f"{summary}     {stamp + ' UTC' if stamp else ''}", LEFT, self.y, "Body", 9, MUTED)
            self.y -= 29

    def console(self, step, path):
        title = "Console text"
        self.next_page(step, title)
        with path.open(encoding="utf-8", errors="replace") as stream:
            for raw in stream:
                for line in wrap(raw.rstrip("\r\n"), WIDTH, "Code", 8):
                    if self.y < BOTTOM:
                        self.next_page(step, title, "Continued")
                    self.draw(line, LEFT, self.y, "Code", 8)
                    self.y -= 12

    def note(self, step, title, message):
        self.next_page(step, title)
        for line in wrap(message, WIDTH, "Body", 10):
            if self.y < BOTTOM:
                self.next_page(step, title, "Continued")
            self.draw(line, LEFT, self.y, color=MUTED)
            self.y -= 14

    def image(self, step, item, path):
        self.next_page(step, item["title"], path.name)
        if path.suffix.lower() == ".svg":
            try:
                from resvg_py import svg_to_bytes
            except ModuleNotFoundError as error:
                raise SystemExit("SVG plots in a PDF need resvg_py in CI Analysis Python. Install with python -m pip install resvg_py==0.5.0.") from error
            raster = svg_to_bytes(svg_string=path.read_text(encoding="utf-8"), width=1600, height=1800)
            picture = ImageReader(BytesIO(bytes(raster)))
        else:
            picture = ImageReader(str(path))
        w, h = picture.getSize()
        scale = min(WIDTH / w, (self.y - BOTTOM) / h)
        w, h = w * scale, h * scale
        self.pdf.drawImage(picture, LEFT + (WIDTH - w) / 2, self.y - h, w, h, mask="auto")

    def table(self, step, item, path):
        delimiter = "\t" if path.suffix.lower() == ".tsv" else ","
        def rows(stream):
            return csv.reader(stream, delimiter=delimiter)
        with path.open(encoding="utf-8-sig", newline="") as stream:
            reader = rows(stream)
            headings = next(reader, [])
            if not headings:
                self.note(step, item["title"], f"{path.name} is empty.")
                return
            widest, count = len(headings), 0
            for row in reader:
                widest = max(widest, len(row))
                count += 1
        headings += [f"Column {n+1}" for n in range(len(headings), widest)]
        for begin in range(0, widest, 5):
            end = min(widest, begin + 5)
            detail = f"{path.name}  /  {count:,} data rows"
            if widest > 5:
                detail += f"  /  Columns {begin+1}-{end} of {widest}"
            widths = [42] + [(WIDTH - 42) / (end - begin)] * (end - begin)
            heading = self.cells(["Row"] + headings[begin:end], widths)
            # Column labels are repeated on each page. Their full text also remains
            # available in the source table for exceptionally long labels.
            heading = [label[:4] for label in heading]
            self.next_page(step, item["title"], detail)
            self.table_row(heading, widths, 0, max(map(len, heading)), header=True)
            with path.open(encoding="utf-8-sig", newline="") as stream:
                reader = rows(stream)
                next(reader)
                for number, row in enumerate(reader, 1):
                    row += [""] * max(0, end - len(row))
                    cells = self.cells([str(number)] + row[begin:end], widths)
                    length, offset = max(map(len, cells)), 0
                    while offset < length:
                        available = int((self.y - BOTTOM - 7) // 10)
                        if available < 1:
                            self.next_page(step, item["title"], detail + "  /  Continued")
                            self.table_row(heading, widths, 0, max(map(len, heading)), header=True)
                            available = int((self.y - BOTTOM - 7) // 10)
                        segment = min(length - offset, available)
                        self.table_row(cells, widths, offset, segment, shade=number % 2 == 0)
                        offset += segment

    @staticmethod
    def cells(values, widths):
        return [list(wrap(value, w - 10, "Body", 8)) for value, w in zip(values, widths)]

    def table_row(self, cells, widths, offset, length, header=False, shade=False):
        height = 7 + 10 * length
        if header or shade:
            self.pdf.setFillColor(GREEN if header else LIGHT)
            self.pdf.rect(LEFT, self.y - height, WIDTH, height, stroke=0, fill=1)
        x = LEFT
        for cell, width in zip(cells, widths):
            for i, value in enumerate(cell[offset:offset + length]):
                self.draw(value, x + 5, self.y - 10 - i * 10, "Body", 8, PAPER if header else INK)
            x += width
        self.y -= height

def main():
    request = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    root = Path(request["base"])
    csv.field_size_limit(16 * 1024 * 1024)
    fonts()
    report = Report(request["pdf"], request["workflow"])
    analyses = request["analyses"]
    report.cover(analyses)
    for source in analyses:
        step = source["step"]
        if "text" in source:
            report.console(step, root / source["text"])
        for item in source["items"]:
            if "error" in item:
                report.note(step, item["title"], item["error"])
                continue
            path = root / item["path"]
            if item["kind"] == "table":
                report.table(step, item, path)
            else:
                report.image(step, item, path)
    report.pdf.save()

if __name__ == "__main__":
    main()
