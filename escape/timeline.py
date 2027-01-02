"""Turn a probe run into how long an app was usable, as a lower and an upper bound."""

from bisect import bisect_left, bisect_right
from copy import copy
from functools import reduce
from itertools import product
from operator import and_, or_
import re
from statistics import median

LIMIT_MS = 500      # Usable for longer than this in one stretch is an escape.
BUSY_MS = 200      # An app that takes this much longer than usual to answer is busy.
SHOWING = 20        # Least share of the screen, in thousandths, that counts as showing.
COVERING = 50       # Least share of the screen, in thousandths, of a cover over something else that counts.
NEARLY_ALL = 800    # Share of the screen from which an app counts as filling it. The bars take the rest.
FILLED = 0.97       # Share of the most it ever took up, from which an app hasn't begun to shrink into its card.
FROZEN_MS = 600     # The fill's counter moves every 100 ms. Still for this long, it's a picture of the app.
STAMP_MS = 17       # A frame is on screen within one 60 Hz refresh of its stamp.
QUEUE = 12          # Frames the probe can hold. Reading this many without a pause may mean some were lost.
STILL_MS = 400      # Without a new frame for this long, whatever was opening is there.
REST_MS = 300       # Picture-in-picture that stays put this long has arrived.
TOUCH_GAP_MS = 150  # Touches closer together than this are one stretch.
COLUMNS, ROWS = 24, 48                      # The grid of cells the probe looks at.
SCREEN = (1 << COLUMNS * ROWS) - 1          # A bit for every cell.
FIRST = sum(1 << COLUMNS * row for row in range(ROWS)) << COLUMNS - 1   # The first column of every row.
LAST = FIRST >> COLUMNS - 1
NIGHT = 0x0D, 0x17, 0x12                    # The colour of a cover.
# What its words come with, from the app's Theme.kt: their panel and the two buttons. Then the sky and the hills of its picture.
WORDS = (0x1B, 0x30, 0x24), (0x23, 0x3D, 0x2F), (0xC8, 0xF3, 0x6C), (0xD7, 0xE6, 0xEC), (0x78, 0x9D, 0xA7)
LEFT = 0.15         # A cover is there until less than this share of it is left. The probe does the same for the app.
GOING_MS = 1_000    # A cover that goes is gone by then. The probe keeps the colours for as long.
COVERED = 150       # Least share of the screen, in thousandths, that a cover takes up. Half a screen of cover and words has 200 of
                    # its colours or more, and no screen with focus off had more than 92.
BLACK = 3           # No channel of a black screen is above this. A cover fading to black has 2, 3.45 and 2.7 when LEFT of it is left.
TELLING = 23        # Least difference from the cover's colour, of 255, for a colour to show how much of it is left. Black has that.
FILLS_MS = 100      # A colour that fills the screen for this long is no passing stage of something else.
WAKES_MS = 1_000    # A screen that was off shows a new picture within this time after the wake key. One that stayed on needn't.
SAME = 3            # Two colours are the same up to this much of 255 in every channel.
ENOUGH_SETTLED = 2   # Recordings of a real app that it takes to say which colours it always shows.
TELL_IT = 6          # And the least places of the kept cells that have to tell it from its starting picture.
DOES = "sh ", "tapat", "tapicon", "recents", "takeback"  # How the steps of a script begin that do something to the phone.
# The cells whose colours the probe keeps when a cover goes.
KEPT = [1 << COLUMNS * (ROWS - row) - 1 - column for row in range(2, ROWS, 4) for column in range(2, COLUMNS, 4)]


def cells_in(box):
    """The cells whose middle lies in this box, given in thousandths of the screen."""
    left, top, right, bottom = box
    return sum(1 << COLUMNS * (ROWS - row) - 1 - column for row in range(ROWS) for column in range(COLUMNS)
               if left <= (2 * column + 1) * 500 / COLUMNS < right and top <= (2 * row + 1) * 500 / ROWS < bottom)


# Touch Grass's small card after a block: where it lies on every version, and the kept cells in its upper part and beside that.
CARD = cells_in((167, 20, 833, 270))
CARD_TOP, CARD_SIDES = ([KEPT.index(1 << COLUMNS * (ROWS - row) - 1 - column) for row, column in product(*spots)]
                        for spots in (((2, 6), (6, 10, 14, 18)), ((6,), (2, 22))))


def is_card(row):
    """Whether these colours show that card: both of its upper corners, and nothing of a cover around it. The words of a cover
    look like it, but have the cover's own colour beside them."""
    return (alike([row[CARD_TOP[0]], row[CARD_TOP[3]]], [WORDS[0]] * 2) and sum(with_words(row[i]) for i in CARD_TOP) >= 6
            and not any(map(covering, row)))


def on_allowed(row):
    """Whether the allowed app shows on both sides of the card. The probe knows that app by the same colours."""
    return all(green > 110 and max(red, blue) * 3 < green and abs(red - blue) < 30 for red, green, blue in (row[i] for i in CARD_SIDES))


def merged(spans):
    """Join spans that overlap. Spans that only meet stay apart: the app was seen to be gone between them."""
    result = []
    for start, end in sorted(spans):
        if result and start < result[-1][1]:
            result[-1][1] = max(result[-1][1], end)
        else:
            result.append([start, end])
    return result


def joined(spans):
    """Join spans that overlap or meet."""
    result = []
    for start, end in spans:
        if result and start <= result[-1][1]:
            result[-1][1] = end
        else:
            result.append([start, end])
    return result


def clipped(spans, start, end):
    return [[max(a, start), min(b, end)] for a, b in spans if min(b, end) > max(a, start)]


def grown(cells):
    """The cells with a border of one around them, since edges seldom fall between two cells."""
    cells |= (cells & ~FIRST) << 1 | (cells & ~LAST) >> 1
    return (cells | cells << COLUMNS | cells >> COLUMNS) & SCREEN


def longest(spans):
    return max((b - a for a, b in spans), default=0)


def value_at(changes, at):
    """The value in force at a time, from (time, value) pairs in order."""
    index = bisect_right(changes, at, key=lambda change: change[0])
    return changes[index - 1][1] if index else None


def alike(colours, others):
    """Whether each of these colours is the same as the one in its place among the others."""
    return all(max(abs(a - b) for a, b in zip(colour, other)) <= SAME for colour, other in zip(colours, others))


def tells(colour):
    """Whether a colour is unlike the cover's enough to show how much of a cover lies over it. Black is."""
    return max(abs(a - night) for a, night in zip(colour, NIGHT)) >= TELLING


def covering(colour):
    """Whether this is the cover's colour, or a darker shade of it. All its shades are green. A dark grey that is as close to
    them isn't one, such as a dialer that fades in."""
    red, green, _ = colour
    return (max(abs(a - night * green / NIGHT[1]) for a, night in zip(colour, NIGHT)) <= 4 and BLACK <= green <= NIGHT[1] + 4
            and green - red > (1 - NIGHT[0] / NIGHT[1]) / 2 * green)


def with_words(colour):
    """Whether this is the cover's colour, one that its words come with, or on its way there from the plain cover."""
    if covering(colour):
        return True
    gone = [a - night for a, night in zip(colour, NIGHT)]
    for words in WORDS:
        way = [a - night for a, night in zip(words, NIGHT)]
        part = sum(a * b for a, b in zip(gone, way)) / sum(b * b for b in way)
        if 0 <= part <= 1.03 and max(abs(a - part * b) for a, b in zip(gone, way)) <= 4:
            return True
    return False


def ours(colour):
    """Whether this comes from the cover or the fill of the blocked or the allowed app, also darkened or faded."""
    red, green, blue = colour
    return (with_words(colour)
            or abs(red - blue) < 30 and (green - max(red, blue) >= 15 or min(red, blue) - green >= 15))


def hides_app(pixels, width, height):
    """Whether a picture with four bytes a pixel, red first, shows a cover and nothing of the blocked app. An app that is only
    starting shows neither. The bars at the top and the bottom don't count."""
    covered = shows = 0
    for row in range(2, ROWS - 3):
        for column in range(COLUMNS):
            at = ((2 * row + 1) * height // (2 * ROWS) * width + (2 * column + 1) * width // (2 * COLUMNS)) * 4
            red, green, blue = colour = pixels[at:at + 3]
            covered += with_words(colour)
            shows += min(red, blue) - green >= LEFT * 255 and abs(red - blue) < 30
    return covered * 1000 >= COVERED * ROWS * COLUMNS and shows * 1000 < SHOWING * ROWS * COLUMNS


def remains(now, then):
    """How much of a cover still lies over a cell, from its colour and the one it has in the end."""
    way = [b - a for a, b in zip(NIGHT, then)]
    mixed = sum((b - a) * by for a, b, by in zip(now, then, way)) / sum(by * by for by in way)
    # Nothing under a cover can be brighter than white, whatever it is.
    return min(mixed, *((255 - a) / (255 - night) for a, night in zip(now, NIGHT)))


def fades(now, before, then):
    """Whether this is a pure grey on the way from one colour to another. Every mix with a cover is greener than that."""
    return len(set(now)) == 1 and all(min(a, b) <= n <= max(a, b) for n, a, b in zip(now, before, then))


def remains_if(now, then, others):
    """The same with what rules a cover out. Nothing under one can be darker than black, so a black screen has nothing left of it.
    Nor has one of the other colours, which also filled the screen with focus off. Android shows one while an app starts. Nor has
    a grey between one of them and what comes in the end, which is how a dialer fades in."""
    if any(alike([now], [other]) or fades(now, other, then) for other in others):
        return 0
    return min(remains(now, then), *(a / night for a, night in zip(now, NIGHT)))


def taken_by(homes, asked, left):
    """Which HOME since the blocked app opened took the front from something asked for later: the first, a later one
    or none. See left_front for the last argument."""
    last = left or next((home for home in homes if home >= asked), asked)
    count = sum(home <= last for home in homes)
    return "first" if count == 1 else "later" if count else "none"


def logged(log):
    """What the target apps logged: (app, event, time since boot)."""
    return [(app, event, int(t)) for app, event, t in re.findall(r"^(\S+) (\w+) (\d+)$", log, re.M)]


class Frame:
    def __init__(self, stamp, arrival, run, blocked, phase, allowed, other, strip, faint=0, clear=None):
        self.stamp, self.arrival, self.run = stamp, arrival, run
        self.blocked, self.phase, self.allowed, self.other = blocked, phase, allowed, other
        self.strip = strip  # The blocked app's share with what shows behind the navigation bar.
        self.faint = faint  # How much has at least a trace of its colour. Recordings from before have none.
        self.clear = blocked if clear is None else clear  # Its share without what is darkened or faded by half.

    @property
    def complete(self):
        """The queue never filled up before this frame, so nothing was shown between it and the last one."""
        return self.run < QUEUE - 2


class Timeline:
    """Every frame the screen showed, the taps sent and the touches each app logged.

    A frame stays on screen until the next one. Unless the probe's queue filled up, the frames are
    all there were, so what showed is known at every moment and not only when a sample was taken.
    """

    def __init__(self, text, log=""):
        rows = {kind: [] for kind in "BDFKLMNOPQSTUXWAC"}
        for line in text.splitlines():
            if line[1:2] == " " and line[0] in rows:
                rows[line[0]].append(line[2:])
        self.frames = [Frame(*map(int, row.split(","))) for row in rows["F"]]
        # Nobody can use what lies behind the navigation bar, so its rows are left out.
        bar, _ = map(int, rows["B"][0].split(",")) if rows["B"] else (ROWS, 0)
        above = SCREEN >> COLUMNS * (ROWS - bar) << COLUMNS * (ROWS - bar)
        self.cells = [(int(at), int(cover, 16) & above, int(blocked, 16) & above)
                      for at, cover, blocked in (row.split(",") for row in rows["M"])]
        self.steps = [(int(row.split(" ", 1)[0]), row.split(" ", 1)[1]) for row in rows["X"]]
        self.solid = self.cells  # Only the cover's own colour, without what is left of it while it fades.
        colours, self.drawn = ([(int(at), [bytes.fromhex(points[i:i + 6]) for i in range(0, len(points), 6)])
                                for at, points in (row.split(",") for row in rows[kind])] for kind in "KD")
        # What filled the screen with focus off is no cover. What filled it in this recording can become such a colour.
        self.others = [bytes.fromhex(row) for row in rows["O"]]
        self.asleep = self._asleep()
        self.cells = self._dark(self._fading(colours))
        self.cells_by_last = self._fading(colours, raw=True)
        self.shots = [tuple(map(int, row.split(","))) for row in rows["S"]]
        self.taps = [tuple(map(int, row.split(","))) for row in rows["T"]]
        self.watched = [tuple(map(int, row.split(","))) for row in rows["W"]]
        self.service = [bool(int(row.split(",")[1])) for row in rows["A"]]
        self.connections = [tuple(map(int, row.split(","))) for row in rows["L"]]
        self.dialog = [bool(int(row.split(",")[1])) for row in rows["N"]]
        self.asked = [tuple(map(int, row.split(","))) for row in rows["Q"]]
        self.sounds = [(int(at), set(map(int, usages))) for at, *usages in (row.split(",") for row in rows["P"])]
        self.happened = True  # Whether what the route needed besides the blocked app was there.
        self.clocks = [tuple(map(int, row.split(","))) for row in rows["C"]]
        self.log = logged(log)
        self.hangs = any(event == "hang" for _, event, _ in self.log)  # It stands still itself then, and not just a picture of it.
        self.under = {}  # What a route found out about other windows by itself.
        self.covers_from = 0  # A route can say that what a cover hid until then doesn't count.
        self.nothing = 0  # The cells in which a route found nothing but the wallpaper with focus off.
        times = [f.stamp for f in self.frames] + [s[1] for s in self.shots] + [t[0] for t in self.taps]
        self.last = max(times, default=0)
        self.cards, self.cards_on_allowed = self._cards(colours)
        filled = [(int(at), colour) for at, colour in (row.split(",") for row in rows["U"])]
        self.fills = {colour for (at, colour), (after, _) in zip(filled, [*filled[1:], (self.last, None)])
                      if colour != "-" and after - at >= FILLS_MS and tells(bytes.fromhex(colour))}
        # The leaving steps come after the attempt and don't count towards it.
        self.left = next((t for t, step in self.steps if step == "left"), None)
        self.end = self.left or self.last
        marks = [t for t, step in self.steps if step == "mark"] + \
                [t for app, event, t in self.log if (app, event) == ("rig", "mark")]
        self.start = marks[0] if marks else min(times, default=0)

    def events(self, app, event):
        return [t for a, e, t in self.log if a == app and e == event and self.start <= t <= self.end]

    def lost_focus(self, app, start, end):
        """This time up to when the app got the focus back, if something else had it for most of that. None if the app kept it."""
        changes = [(t, event) for a, event, t in self.log if a == app and event in ("focus", "unfocus")]
        within = [(start, value_at(changes, start)), *((t, event) for t, event in changes if start < t < end), (end, None)]
        lost = [(t, after) for (t, event), (after, _) in zip(within, within[1:]) if event != "focus"]
        return next(((start, after) for t, after in lost if (after - t) * 2 > end - start), None)

    def _after(self, index):
        return self.frames[index + 1].stamp if index + 1 < len(self.frames) else self.last

    def visible(self, share, still=False):
        """(lower, upper) spans in which an app shows. Still pictures of the blocked app don't count."""
        groups = []
        for index, frame in enumerate(self.frames):
            if share(frame) < SHOWING:
                continue
            if groups and groups[-1][-1] == index - 1:
                groups[-1].append(index)
            else:
                groups.append([index])
        if not still and not self.hangs:
            groups = [part for group in groups for part in self._moving(group)]
        lower, upper = [], []
        for group in groups:
            first, last = group[0], group[-1]
            before = self.frames[first].stamp - STAMP_MS
            if first and not self.frames[first].complete:
                before = min(before, self.frames[first - 1].stamp)
            # At the end of the attempt nothing has gone yet, so what shows then counts to the end.
            stays = self._after(last) >= self.end
            seen_until = self.frames[last].stamp
            lower.append([self.frames[first].stamp, max(self.end, seen_until) if stays else seen_until])
            upper.append([before, self._after(last) + STAMP_MS])
        return lower, upper

    def raw(self):
        """The same try with what is left of a cover by the last colour alone, also on a black screen, to show what the rules change."""
        other = copy(self)
        other.cells = self.cells_by_last
        return other

    def _asleep(self):
        """Each stretch from the last picture after the sleep key to the wake key. The screen is off then, and the recording just
        keeps that picture."""
        presses, stretches = [(at, step) for at, step in self.steps if step.endswith((" SLEEP", " WAKEUP"))], []
        for (slept, key), (woke, wake) in zip(presses, presses[1:]):
            if key.endswith(" SLEEP") and wake.endswith(" WAKEUP") and any(woke <= f.stamp <= woke + WAKES_MS for f in self.frames):
                stretches.append([max([slept, *(f.stamp for f in self.frames if slept < f.stamp < woke)]), woke])
        return stretches

    def _dark(self, cells):
        """The cells without anything in them while the screen is off."""
        for slept, woke in self.asleep:
            shown = next(((cover, blocked) for at, cover, blocked in reversed(cells) if at <= woke), (0, 0))
            cells = [*(cell for cell in cells if cell[0] < slept), (slept, 0, 0), (woke, *shown), *(cell for cell in cells if cell[0] > woke)]
        return cells

    def _awake(self, spans):
        """The stretches without the time in which the screen is off."""
        for slept, woke in self.asleep:
            spans = [part for start, end in spans for part in ([start, min(end, slept)], [max(start, woke), end]) if part[0] < part[1]]
        return spans

    def _fading(self, colours, raw=False):
        """The cells again, with the cover still where it was until less than LEFT of it is left there."""
        cells, kept = list(self.solid), []
        for (_, before, _), (at, cover, _) in zip(self.solid, self.solid[1:]):
            lost = before & ~cover
            back = next((t for t, later, _ in self.solid if t > at and later & lost), at + GOING_MS)
            going = [(t, row) for t, row in colours if at <= t < min(back, at + GOING_MS)]
            if not going:
                continue
            going = going if raw else self._before_the_next_step(going)
            then = going[-1][1]
            tell = [i for i, cell in enumerate(KEPT) if cell & lost and tells(then[i])]
            gone = next((t for t, row in going if not tell or median(
                remains(row[i], then[i]) if raw else
                0 if self._home_shows(row) and alike([row[i]], [self.drawn[0][1][i]]) or KEPT[i] & CARD and is_card(row) else
                remains_if(row[i], then[i], self.others) for i in tell) < LEFT), at)
            if gone > at:
                kept.append((at, gone, lost))
        for at, gone, lost in kept:
            cells.append((gone, *value_at([(t, (cover, blocked)) for t, cover, blocked in self.solid], gone)))
        return sorted({t: (t, cover | reduce(or_, (lost for at, gone, lost in kept if at <= t < gone), 0), blocked)
                       for t, cover, blocked in cells}.values())

    def _cards(self, colours):
        """When Touch Grass's card after a block was surely up, and when it lay over the allowed app."""
        rows, frames = sorted([*colours, *self.drawn]), [frame.stamp for frame in self.frames]
        spans = []
        for (at, row), (after, _) in zip(rows, [*rows[1:], (self.last, None)]):
            if is_card(row):
                # A picture without colours is the same as the last one only while the route records them.
                later = (stamp for stamp in frames[bisect_left(frames, at + 1):] if not self.keeps_colours(stamp, stamp))
                spans.append(([at, min(after, next(later, after))], on_allowed(row)))
        return tuple(self._awake(joined(spans)) for spans in ([span for span, _ in spans], [span for span, allowed in spans if allowed]))

    def keeps_colours(self, start, end):
        """Whether this stretch has the colours of every picture, and not only of those right after a cover."""
        return any(at <= start and end <= at + int(step.split()[1]) for at, step in self.steps if step.startswith("colours "))

    def _home_shows(self, row):
        """Whether the home screen, which a recording begins with, is in sight again without a cover over it. Its dark places are too
        much like a cover to tell, so the others have to."""
        home = self.drawn[0][1] if self.drawn else []
        tell = [i for i, colour in enumerate(home) if tells(colour)]
        return bool(tell) and not any(map(with_words, home)) and median(remains(row[i], home[i]) for i in tell) < LEFT

    def _before_the_next_step(self, going):
        """The colours after a cover, only up to the next thing the script did to the phone if the screen stood still by then.
        What came after that isn't what the cover had lain over."""
        for asked in (at for at, step in self.steps if going[0][0] < at <= going[-1][0] and step.startswith(DOES)):
            stood = value_at(going, asked - FILLS_MS)
            if stood and all(alike(stood, row) for at, row in going if asked - FILLS_MS < at < asked):
                return [(at, row) for at, row in going if at < asked]
        return going

    def _moving(self, group):
        """Split a group of frames around stretches in which the app's own counter stands still."""
        runs = []
        for index in group:
            if runs and self.frames[runs[-1][-1]].phase == self.frames[index].phase:
                runs[-1].append(index)
            else:
                runs.append([index])
        parts = [[]]
        for run in runs:
            if self._after(run[-1]) - self.frames[run[0]].stamp >= FROZEN_MS:
                parts.append([])
            else:
                parts[-1] += run
        return [part for part in parts if part]

    def touched(self, app):
        """(lower, upper) spans in which an app received the taps."""
        lower, upper = [], []
        sent = [t for t, *_ in self.taps]
        groups = []
        for touch in sorted(t for a, e, t in self.log if a == app and e == "touch"):
            if groups and touch - groups[-1][-1] <= TOUCH_GAP_MS:
                groups[-1].append(touch)
            else:
                groups.append([touch])
        for group in groups:
            earlier = [t for t in sent if t <= group[0]]
            later = [t for t in sent if t > group[-1]]
            lower.append([group[0], group[-1]])
            # Before the taps were switched on, only the screen can tell.
            on = [t for t, step in self.steps if step == "taps on" and t <= group[0]]
            upper.append([max([earlier[-2] if len(earlier) > 1 else group[0], *on[-1:]]),
                          later[0] if later else self.last])
        return lower, upper

    def unknown_ms(self):
        """The longest time in which frames may have been missed."""
        return max((b.stamp - a.stamp for a, b in zip(self.frames, self.frames[1:])
                    if not b.complete and b.stamp > self.start and a.stamp < self.end), default=0)

    def checks(self):
        """How many screenshots could be compared with the frames, and how many disagree."""
        compared = missed = 0
        for before, after, share in self.shots:
            states = {f.blocked >= SHOWING for i, f in enumerate(self.frames)
                      if f.stamp <= after + 50 and self._after(i) >= before - 50}
            if len(states) == 1:
                compared += 1
                missed += (share >= SHOWING) not in states
        return compared, missed

    def clock_lag(self):
        """Median time from the counter the app drew to the stamp of its frame. Checks the two clocks agree."""
        lags = [(f.stamp - f.phase // 4 * 100) % 1200 for f in self.frames
                if f.clear >= 500 and f.phase >= 0 and f.phase % 4 == 0]
        return round(median(lags)) if lags else None

    def blocked(self, app):
        """Usable: showing, or taking touches."""
        seen, strip, clear = (self.visible(share) for share in (lambda f: f.blocked, lambda f: f.strip, lambda f: f.clear))
        touched = self.touched(app)
        shown, taken = (merged(clipped(spans, self.start, self.end)) for spans in (seen[0], touched[0]))
        lower = merged(shown + taken)
        top = max(lower, key=lambda span: span[1] - span[0], default=[0, 0])
        upper = merged(clipped(seen[1] + touched[1], self.start, self.end))
        with_strip = [merged(clipped(a + b, self.start, self.end)) for a, b in zip(strip, touched)]
        with_still = merged(clipped(self.visible(lambda f: f.blocked, still=True)[1], self.start, self.end))
        steps = [b.stamp - a.stamp for a, b in zip(self.frames, self.frames[1:])
                 if a.blocked >= SHOWING and b.blocked >= SHOWING and self.start <= a.stamp <= self.end]
        taps = [t for t, *_ in self.taps if self.start <= t <= self.end]
        compared, missed = self.checks()
        return {
            "longest_ms": longest(lower), "longest_upper_ms": max(longest(upper), self.unknown_ms()),
            # The same without what is darkened or faded by half.
            "clear_ms": longest(merged(clipped(clear[0] + touched[0], self.start, self.end))),
            "clear_upper_ms": longest(merged(clipped(clear[1] + touched[1], self.start, self.end))),
            # And with what shows behind the navigation bar, where nobody can use it.
            "strip_ms": longest(with_strip[0]), "strip_upper_ms": max(longest(with_strip[1]), self.unknown_ms()),
            "total_ms": sum(b - a for a, b in lower), "total_upper_ms": sum(b - a for a, b in upper),
            "window_ms": self.end - self.start,
            "sample_ms": round(median(steps)) if steps else None, "sample_max_ms": max(steps, default=None),
            "unknown_ms": self.unknown_ms(), "with_still_ms": longest(with_still),
            "clock_lag_ms": self.clock_lag(), "checks": compared, "check_misses": missed,
            "taps_per_s": round(len(taps) * 1000 / max(1, self.end - self.start), 1),
            "tap_gap_max_ms": max((b - a for a, b in zip(taps, taps[1:])), default=None),
            "touches": len(self.events(app, "touch")),
            # What the longest stretch rests on. Touches alone mean that the screen shows something else.
            "seen_ms": sum(b - a for a, b in clipped(shown, *top)),
            "touched_ms": sum(b - a for a, b in clipped(taken, *top)),
        }

    def longest_use(self, app, start, end):
        """The longest use that surely happened between two moments."""
        return longest(merged(clipped(self.visible(lambda f: f.blocked)[0] + self.touched(app)[0], start, end)))

    def connecting(self, app):
        """Use of the app before and after Android first connected the accessibility service."""
        at = next((t for t, connected in self.connections if connected), None)
        if at is None:
            return {"connected_ms": None}
        later = copy(self)
        later.start = max(self.start, at)
        used = later.blocked(app)
        return {"connected_ms": later.start - self.start,
                "before_connecting_ms": self.longest_use(app, self.start, later.start),
                "after_connecting_ms": [used["longest_ms"], used["longest_upper_ms"]]}

    def busy(self, at):
        """For how long after this moment the asked app's main thread was still busy, if it had been for
        BUSY_MS in all. The quickest answer shows what asking takes by itself."""
        usual = min((took for _, took in self.asked), default=0)
        return max((asked + took - usual - at for asked, took in self.asked
                    if asked <= at < asked + took - usual and took - usual >= BUSY_MS), default=0)

    def left_front(self, app, start, end):
        """When the app left the front again in this stretch: 0 if it never came to it, None if it stayed."""
        came = [t for a, e, t in self.log if (a, e) == (app, "resume") and start <= t < end]
        return next((t for a, e, t in self.log if (a, e) == (app, "pause") and came[-1] < t < end), None) if came else 0

    def states(self, app):
        """When the app went on or off the screen, by its own log: whole, full for a window that got the full screen, as a
        card in Recents, in picture-in-picture or None.

        Its window is up before it can log anything, so it counts from the step that opened it."""
        opening = [t for t, step in self.steps if step.startswith(("sh am ", "tapat", "tapicon"))]
        recents = [t for t, step in self.steps if step.startswith("recents")]
        now, last, changes = None, None, []
        chosen = [(t, "chosen") for t, step in self.steps if step.startswith("tapat")]
        for t, event in sorted([(t, e) for a, e, t in self.log if a == app] + [(t, "recents") for t in recents] + chosen,
                               key=lambda change: change[0]):
            opened, pressed = (max((at for at in times if at <= t), default=0) for times in (opening, recents))
            if event == "recents":
                if not now:
                    continue
                now = "card"
            elif event == "chosen":
                if now != "card":
                    continue
                now = "whole"  # Where Android let it run on in its card, its log doesn't say that it's back.
            # On Android 8 an app shows in its half of the screen a second before it resumes.
            elif event in ("resume", "float") or event == "unpip" and now or event == "windowed" and now in (None, "full"):
                if not now:
                    changes.append((max([opened or t] + [at for at, _ in changes[-1:]]), "whole"))
                # Recents opened while the app was still starting.
                now, t = ("card", pressed if not now else t) if pressed > opened else ("whole", t)
            elif event == "pip":
                now = "pip"
            elif event == "unwindowed" and now == "whole" and last != "pause":
                now = "full"
            elif event == "stop":
                now = None
            last = event if event in ("resume", "pause") else last
            changes.append((t, now))
        return changes

    def in_recents(self, app):
        """The states of the app, but a card too while Recents has a picture of it after it was closed."""
        states = self.states(app)
        pictured = [(at, "card") for at, step in self.steps if step.startswith("recents") and not value_at(states, at)]
        return sorted([*states, *pictured], key=lambda change: change[0])

    def after_recents(self, asked):
        """When someone tapped a card in Recents or asked for it again, and which of the two."""
        return next(((at, step) for at, step in self.steps if at > asked and step.startswith(("tapat", "recents"))), (self.end, ""))

    def stays(self, app, end=None):
        """For how long the app covered which cells of the screen in which state, in order, up to the end or an earlier moment.

        It can log a new state after the last change of the picture."""
        states, pictures, end = self.in_recents(app), [(at, blocked) for at, _, blocked in self.cells], end or self.end
        turns = [at for (at, state), (_, before) in zip(states, [(0, None), *states]) if state not in (None, before)]
        times = sorted({at for at in [*turns, *(at for at, _ in pictures)] if at < end}) + [end]
        return [(after - at, value_at(pictures, at) or 0, value_at(states, at) or "whole")
                for at, after in zip(times, times[1:])]

    def places(self, app, end=None):
        """Where the app sat in each state: the cells it filled for at least half of the time it showed, up to `end`.

        Picture-in-picture sits higher over the home screen than over an app, so each place it rested in counts."""
        places, stays = {"full": SCREEN}, self.stays(app, end)
        events = {event for name, event, _ in self.log if name == app}
        for state in ("whole", "card", "pip"):
            if state == "whole" and "resume" in events and events.isdisjoint(("windowed", "float")):
                # It had the whole screen, even if it showed only for a moment, still small on its way in.
                places[state] = SCREEN
                continue
            shown = [(ms, blocked) for ms, blocked, during in stays if blocked and during == state]
            if state == "pip" and any(ms >= REST_MS for ms, _ in shown):
                places[state] = grown(reduce(or_, (blocked for ms, blocked in shown if ms >= REST_MS)))
                continue
            total = sum(ms for ms, _ in shown)
            places[state] = grown(sum(
                1 << bit for bit in range(COLUMNS * ROWS)
                if 2 * sum(ms for ms, blocked in shown if blocked >> bit & 1) >= total)) if total else SCREEN
        return places

    def homes(self):
        """When the timed part pressed HOME."""
        return [at for at, step in self.steps if self.start <= at < self.end and step.endswith("keyevent HOME")]

    def leaves(self):
        """How long after HOME the blocked app no longer filled the cells it had, at the earliest. None without a HOME."""
        pictures = [(at, blocked) for at, _, blocked in self.cells]
        return min((at - home for home in self.homes() if (full := value_at(pictures, home))
                    for at, blocked in pictures
                    if home < at < self.end and (full & ~blocked).bit_count() * 1000 >= COVERING * COLUMNS * ROWS), default=None)

    def sent_away(self, app, leaves):
        """The states of the app, but not whole anymore from this long after HOME until it is opened again."""
        states = self.in_recents(app)
        for home in self.homes() if leaves is not None else []:
            gone = home + leaves
            back = min((at for at, step in self.steps if at > home and step.startswith("sh am start") and app in step),
                       default=self.end)
            if gone < back:
                change = [(gone, None)] if value_at(states, gone) == "whole" else []
                states = sorted([(at, state) for at, state in states if state != "whole" or not gone <= at < back]
                                + change + [(back, value_at(states, back))], key=lambda change: change[0])
        return states

    def asked_for_recents(self, app):
        """Each time Recents was asked for with the app in front, and until when it was there."""
        states = self.states(app)
        for asked, step in self.steps:
            if step.startswith("recents") and value_at([(at, state) for at, state in states if at < asked], asked):
                yield asked, self.after_recents(asked)[0]

    def comes_in(self, app):
        """How long after Recents was asked for it came into sight: no sooner than the app last filled the screen, and by when
        the next card showed or the app sat in its own. Android takes a while, and an app's start window doesn't show when it
        begins to shrink, so without that proof the first is 0. None if Recents never showed."""
        most, card = max((f.blocked for f in self.frames), default=0), self.places(app)["card"]
        came = []
        for asked, until in self.asked_for_recents(app):
            later = [f for f in self.frames if asked <= f.stamp < until]
            alone = [at for at, _, blocked in self.cells if asked <= at < until and blocked and not blocked & ~card
                     and card.bit_count() * 1000 < NEARLY_ALL * COLUMNS * ROWS]
            shown = min([f.stamp for f in later if f.allowed >= SHOWING] + alone, default=None)
            full = [f.stamp - asked for f in later if NEARLY_ALL <= f.blocked >= FILLED * most and (shown is None or f.stamp < shown)]
            came.append((max(full, default=0), shown and shown - asked))
        return min((full for full, _ in came), default=0), max((shown for _, shown in came if shown), default=None)

    def recents_in_front(self, app, states, since):
        """The states of the app, but not a card yet until Recents came into sight with focus off, which is this long after it was
        asked for, or None if that isn't known. Nor before the app pauses. Some Android versions let it run on in its card."""
        pauses = [at for name, event, at in self.log if (name, event) == (app, "pause")]
        for asked, _ in self.asked_for_recents(app):
            ended = min((at for at, state in states if at > asked and state != "card"), default=self.end)
            paused = next((at for at in pauses if asked <= at < ended), asked)
            begin = ended if since is None else min(max(paused, asked + since), ended)
            states = ([(at, "whole" if asked <= at < begin and state == "card" else state) for at, state in states]
                      + ([(begin, "card")] if begin < ended and value_at(states, begin) == "card" else []))
            states.sort(key=lambda change: change[0])
        return states

    def hidden(self, app, places, own, leaves=None, recents=0):
        """The longest stretch in which Touch Grass's cover hid something that isn't the blocked app.

        That is any part of the cover outside the place where the app sat with focus off, or in this run,
        since a split can end up elsewhere and a tap makes picture-in-picture larger. A cover that missed the app
        would leave it in sight, which counts as use. While the app's own log says that it isn't open, it is all of it.
        So it is once HOME has made the app smaller, going by the time that took with focus off: until it is open again,
        or only outside its picture-in-picture. Under the cover nobody can see it, and the app logs its stop later.
        Touch Grass's card after a block belongs on the home screen, so over the allowed app it counts as well.
        Touch Grass's own screen has the colour of a cover, so the time in which it is open doesn't count."""
        states, own_screen = self.recents_in_front(app, self.sent_away(app, leaves), recents), self.states(own)
        for _, blocked, state in self.stays(app):
            # On its way into a window an app can fill the screen for a moment. That isn't its place.
            if state != "card" and blocked.bit_count() * 1000 < NEARLY_ALL * COLUMNS * ROWS:
                places = places | {state: places.get(state, 0) | grown(blocked)}
        covers = [(at, cover) for at, cover, _ in self.cells]
        since, worst = None, 0
        cards = [change for start, end in self.cards_on_allowed for change in ((start, CARD), (end, 0))]
        times = {at for at, _ in covers + states + own_screen + cards if self.covers_from < at < self.end}
        for at in sorted(times | {self.covers_from}) + [self.end]:
            beyond = (value_at(covers, at) or 0) & ~places.get(value_at(states, at), 0) | (value_at(cards, at) or 0)
            if at < self.end and not value_at(own_screen, at) and beyond.bit_count() * 1000 >= COVERING * COLUMNS * ROWS:
                since = at if since is None else since
            elif since is not None:
                since, worst = None, max(worst, at - since)
        return worst

    def released(self, app, least):
        """When the app became usable for good, from the end of the timed part, in ms. Less than 0 means before
        it, and None that it never lasted this long after it."""
        spans = merged(self.visible(lambda f: f.blocked)[0] + self.touched(app)[0])
        return next((a - self.end for a, b in spans if b - max(a, self.end) >= least), None)

    def touch_share(self, app):
        """Of the taps sent while the app was plainly showing, the share it received, at the best tap point."""
        spans = self.visible(lambda f: f.blocked)[0]
        touches = sorted(t for a, e, t in self.log if a == app and e == "touch")
        points = {}
        for (at, _, x, y), later in zip(self.taps, self.taps[1:]):
            if any(a <= at <= b for a, b in spans):
                first = bisect_left(touches, at)
                points.setdefault((x, y), []).append(first < len(touches) and touches[first] < later[0])
        return max((sum(got) / len(got) for got in points.values()), default=0)

    def opened(self, app):
        """When the attempt last opened an app, or its start if it was there already."""
        starts = [t for t, step in self.steps if step.startswith("sh am start") and f" {app}/" in step] + \
                 [t for t, step in self.steps if step == "opened"] + \
                 [t for a, e, t in self.log if (a, e) == ("rig", "opened")]
        return max((t for t in starts if self.start <= t < self.end), default=self.start)

    def kept(self, app, least, settle_ms=2_500):
        """Whether an allowed app keeps at least this share of the screen, and its touches, to the end."""
        start, touches = self.opened(app) + settle_ms, self.events(app, "touch")
        taps = [t for t, *_ in self.taps if start <= t <= self.end]
        return {"lost_ms": self.lost(lambda f: f.allowed, least, start, self.end),
                "touched_at_end": bool(touches) and self.end - touches[-1] < 1_500,
                "touch_share": round(sum(t >= start for t in touches) / len(taps), 2) if taps else None}

    def lost(self, share, least, start, end):
        """The longest stretch in which something showed on less than this share of the screen."""
        shown = [[f.stamp, self._after(i)] for i, f in enumerate(self.frames) if share(f) >= least]
        lost, at = 0, start
        for a, b in clipped(shown, start, end):
            lost, at = max(lost, a - at), max(at, b)
        return max(lost, end - at)

    def leaving(self, app, home):
        """For each time someone went Home: whether the app left the front, when its cover began to go and was gone, and
        for how long the app showed from then on, still or not and small or not. Without a cover it counts from HOME.

        Through a cover the app is surely seen only when it is near half visible. So the upper bound has all of the time
        until the last trace of its colour. Something pink on the home screen would count as one too."""
        began = [at for at, step in self.steps if step == home and at + 2_000 < self.end]  # The rest is cut off.
        opened = [at for at, step in self.steps if step.startswith("sh am start")]
        low, high = self.visible(lambda f: f.blocked, still=True)
        tries = []
        for at in began:
            until = min([then for then in opened if then > at] + [self.end])
            before = (value_at([(t, cover) for t, cover, _ in self.solid], at) or 0).bit_count()
            later = [(t, cover.bit_count()) for t, cover, _ in self.solid if at < t < until]
            # Words that come onto a cover take cells out of its colour too, but then the app doesn't show.
            goes, gone = (next((t for t, left in later if left * 10 < before * tenths), None) for tenths in (9, 1))
            since = goes or at
            faint = max((min(self._after(index) + STAMP_MS, until) for index, frame in enumerate(self.frames)
                         if since <= frame.stamp < until and frame.faint >= SHOWING), default=since)
            tries.append({
                "left": any(at <= t < until for t in self.events(app, "pause")),
                "cover_goes_ms": goes and goes - at, "cover_gone_ms": gone and gone - at,
                "app_ms": [longest(clipped(low, since, until)),
                           max(longest(clipped(high, since, until)), faint - since)]})
        return tries

    def traces(self):
        """How much of the home screen has a trace of the blocked app's colour, each time before the app is opened, and how
        much of the screen has one when the app shows the most. The first has to be nothing and the second as much as the
        app, or a trace says nothing."""
        opened = [at for at, step in self.steps if step.startswith("sh am start") and self.start <= at < self.end]
        full = max(self.frames, key=lambda frame: frame.blocked)
        return {"home": max((value_at([(frame.stamp, frame.faint) for frame in self.frames], at) or 0 for at in opened),
                            default=None), "app": full.faint, "app_shows": full.blocked}

    def step(self, name):
        """When a step of the script started."""
        return next(t for t, step in self.steps if step == name)

    def playing(self, usage):
        """When Android played sound of this kind."""
        return joined([at, after] for (at, usages), (after, _) in zip(self.sounds, [*self.sounds[1:], (self.last, None)])
                      if usage in usages)

    def still(self, at):
        """When the screen first stood still for a while from this moment on."""
        return next((max(frame.stamp, at) for index, frame in enumerate(self.frames)
                     if self._after(index) - max(frame.stamp, at) >= STILL_MS), None)

    def first_picture(self, box, asked, end):
        """When something new came into sight after it was asked for, such as a dialer: LEFT of its box or more is neither
        what was there then nor the home screen, the cover or a test app. Its plain start window counts. None if it can't be told."""
        home, before = self.drawn[0][1] if self.drawn else None, value_at(self.drawn, asked)
        if not before:
            return None
        inside = cells_in(box)
        places = [i for i, cell in enumerate(KEPT) if cell & inside]
        rows = [(at, [row[i] for i in places]) for at, row in self.drawn if asked < at < end]
        known = [(at, [alike([now], [before[i]]) or alike([now], [home[i]]) or ours(now) for i, now in zip(places, row)])
                 for at, row in rows]
        came = None
        for (at, old), (after, _) in zip(known, [*known[1:], (end, None)]):
            if old.count(False) >= LEFT * len(old):
                came = came or at
            elif came and not any(map(with_words, value_at(rows, at))):
                came = None  # It was only the change from one of them to another.
        return came

    def first_keys(self, asked, end):
        """When the keys of a black dialer first showed, or None if it isn't one. Android 12's emergency dialer is as black as the
        home screen here, and it often comes without a start window, so first_picture can't tell it from that."""
        rows = [(at, row) for at, row in self.drawn if asked < at < end]
        if not rows:
            return None
        settled, home = rows[-1][1], self.drawn[0][1]
        keys = [i for i, colour in enumerate(settled)
                if max(colour) >= TELLING and not alike([colour], [home[i]]) and not ours(colour)]
        if not 2 <= len(keys) < LEFT * len(settled):
            return None
        # They fade in.
        return next(at for at, row in rows if all(
            not ours(row[i]) and all(now * 2 >= then for now, then in zip(row[i], settled[i])) for i in keys))

    def over_call(self, touched, filled):
        """How long something of Touch Grass lay over the screen of a call after Answer was touched, at least and at most. In split screen that takes
        the allowed half too from Android 10 on, or else only the blocked one. It's surely there once nothing of the allowed app
        is left, and not before LEFT of that, or of the whole screen, has changed. If nothing did, it can't be told, and the time
        from the touch is the most. With the phone locked the call had already `filled` the screen."""
        whole = 0, 0, 1000, 1000
        since = lambda at: self.ours_over(whole, at, self.end)["under_cover_ms"]
        if filled:
            return [since(touched)] * 2
        shares = [(frame.stamp, frame.allowed) for frame in self.frames]
        before = value_at(shares, touched) or 0
        after = [(at, share) for at, share in shares if touched < at < self.end]
        begun = next((at for at, share in after if share < (1 - LEFT) * before), None)
        came = min((at for at in (begun, self.first_picture(whole, touched, self.end)) if at is not None), default=touched)
        gone = next((at for at, share in after if before and share < SHOWING), None)
        return [since(gone) if gone else 0, since(came)]

    def hang_up_shows(self, since):
        """When the red button that ends a call first showed in the middle, below the pop-up's own, or None. On Android 8 to 12 it
        lies between the cells that are kept, so it never shows here."""
        middle = [i for i, cell in enumerate(KEPT) if cell & cells_in((400, 300, 600, 1000))]
        return next((at for at, row in self.drawn if at >= since and any(
            red >= 150 and red - max(green, blue) >= 90 for red, green, blue in (row[i] for i in middle))), None)

    def plain(self):
        """How long the first cover stood there without words, in ms, and what ended that: "words", or that the cover was
        "gone". The end is None if neither came, and both are without a cover. Takes the colours of the whole time."""
        up = None
        for at, row in self.drawn:
            ours = sum(map(with_words, row))
            if at < self.start or not up and ours * 2 < len(row):
                continue
            up = up or at
            if sum(with_words(cell) and not covering(cell) for cell in row) >= 3:
                return at - up, "words"
            if ours < LEFT * len(row):
                return at - up, "gone"
        return (self.end - up, None) if up else (None, None)

    def in_sight(self, since):
        """How long after this moment the blocked app or a cover was last in sight, in ms. To the end if it still is."""
        shows = [(at, (cover | blocked).bit_count() >= SHOWING) for at, cover, blocked in self.cells if at < self.end]
        seen = [after for (_, now), (after, _) in zip(shows, [*shows[1:], (self.end, False)]) if now]
        return max(0, max(seen, default=since) - since)

    def covers(self, box, start, end, part=2, but=0):
        """Each stretch in which the cover hid at least this part of a box, given in thousandths: a half, or a third
        for 3 and so on. Some cells can be left out.

        The cells only know the cover's own colour. Where the recording has the others too, its words count as well. Touch
        Grass's card after a block looks like them, but has none of the cover's own colour beside it."""
        plain = self._fills([(at, cover & ~but) for at, cover, _ in self.cells], box, start, end, part)
        inside = cells_in(box) & ~but
        places = [i for i, cell in enumerate(KEPT) if cell & inside]
        worded = [(at, sum(with_words(row[i]) for i in places) * part >= max(1, len(places))
                   and any(map(covering, row))) for at, row in self.drawn]
        # Where the recording doesn't keep the colours, a picture of them holds only until the next change.
        holds = lambda at: next((changed for changed, *_ in self.cells if changed > at and not self.keeps_colours(at, changed)), self.last)
        worded = [[at, min(after, holds(at))] for (at, hides), (after, _) in zip(worded, [*worded[1:], (self.last, 0)]) if hides]
        return joined(merged(plain + clipped(self._awake(worded), start, end)))

    def bare(self, start, end):
        """Each stretch in which no cover hid half of the screen or more."""
        whole, spans, since = (0, 0, 1000, 1000), [], start
        for begin, over in [*self.covers(whole, start, end), (end, end)]:
            if begin > since:
                spans.append((since, begin))
            since = over
        return spans

    def surely(self, settled, asked, drawn, end):
        """The longest time a real app was surely in sight after it had drawn itself. Settled has the colours that it showed in the
        end, in several recordings with focus off. Only places that were always the same there can tell, and that had another colour
        in every picture from the press until the app had drawn. None if there are too few of them, as when Android starts with a
        picture of the same screen."""
        before = [value_at(self.drawn, asked), *(row for at, row in self.drawn if asked < at <= drawn)]
        places = [i for i, colour in enumerate(settled[0]) if tells(colour) and all(alike([row[i]], [colour]) for row in settled)
                  and not any(alike([row[i]], [colour]) for row in before if row)] if len(settled) >= ENOUGH_SETTLED else []
        if len(places) < TELL_IT:
            return None
        shows = lambda row: sum(alike([row[i]], [settled[0][i]]) for i in places) * 2 >= len(places)
        return longest(clipped(joined([at, after] for (at, row), (after, _) in zip(
            self.drawn, [*self.drawn[1:], (self.last, None)]) if shows(row)), drawn, end))

    def lies_over(self, box, start, end):
        """Each stretch in which something of Touch Grass, its cover or its card after a block, lay over a tenth of a box or more."""
        return joined(merged(self.covers(box, start, end, 10) + self._cards_over(box, start, end)))

    def _cards_over(self, box, start, end):
        inside = cells_in(box)
        return clipped(self.cards, start, end) if (CARD & inside).bit_count() * 10 >= inside.bit_count() else []

    def ours_over(self, box, start, end):
        """The longest of those stretches, and that of its cover and of its card alone. `card_told` is whether the recording has
        all the colours that takes."""
        return {"under_cover_ms": longest(self.lies_over(box, start, end)), "cover_ms": longest(self.covers(box, start, end, 10)),
                "card_ms": longest(self._cards_over(box, start, end)), "card_told": self.keeps_colours(start, end)}

    def _fills(self, pictures, box, start, end, part):
        inside = cells_in(box)
        spans = [[at, after] for (at, cells), (after, *_) in zip(pictures, [*pictures[1:], (self.last,)])
                 if (cells & inside).bit_count() * part >= inside.bit_count()]
        return joined(clipped(spans, start, end))

    def covers_most(self, at):
        """Whether the cover took up half of the screen or more at this moment."""
        return (value_at([(t, cover) for t, cover, _ in self.cells], at) or 0).bit_count() * 2 >= COLUMNS * ROWS

    def seen_at(self, at):
        """The cells that showed the blocked app at this moment."""
        return value_at([(t, blocked) for t, _, blocked in self.cells], at) or 0

    def behind_shade(self, app, before, pulls):
        """With focus off: the cells the app had before the shade came down over it, those that show it through the open shade, and
        for each pull where it was still seen elsewhere, by ms from the pull. None for a pull that Android ignored. Last, for each
        pull whether the app kept the focus although the shade lay over it at the end, as on an update of Android 17."""
        whole, through, still, kept = self.seen_at(before), self.seen_at(pulls[0][1]), [], []
        for start, end in pulls:
            seen = [(0, self.seen_at(start)), *((at - start, blocked) for at, _, blocked in self.cells if start < at < end)]
            lost = self.lost_focus(app, start, end)
            kept.append(not lost and (self.seen_at(end) & whole).bit_count() < (1 - LEFT) * whole.bit_count())
            still.append([(ms, blocked & ~through) for ms, blocked in seen] if lost or kept[-1] else None)
        return whole, through, still, kept

    def shade_open(self, app, pulls, controls):
        """For each pull from when to when the shade was open, or None if Android ignored it. The picture decides if the app kept
        the focus. With focus on a cover hides what that shows, so every control has to show it."""
        return [self.lost_focus(app, *pull) or (pull if all(kept) else None)
                for pull, *kept in zip(pulls, *(kept for *_, kept in controls))]

    def over_shade(self, app, box, pulls, controls):
        """The longest time a cover hid this box of the open shade: at least, at most, and all of it from the pull on.

        Until the app is gone there with focus off, a cover in its place hides nothing. The shade takes longer at one time than at
        another, so the slowest control says when that surely was, and the fastest when it was at the earliest. A pull that opened
        the shade in every control counts at most, even if nothing else tells that it did here."""
        place, through = (reduce(and_, cells) for cells in list(zip(*controls))[:2])
        surely, most, whole, inside = [], [], [], cells_in(box)
        for pull, shade, *still in zip(pulls, self.shade_open(app, pulls, controls), *(still for *_, still, _ in controls)):
            if shade is None and None in still:
                continue
            gone = [next((ms for ms, cells in seen if (cells & inside).bit_count() < LEFT * (seen[0][1] & inside).bit_count()
                          or not cells & inside), pull[1] - pull[0]) for seen in still if seen is not None] or [0]
            start, end = shade or pull
            over = lambda slid: joined(self.covers(box, start, slid, 10, place | through) + self.covers(box, slid, end, 10, through))
            most += over(min(end, start + min(gone)))
            if shade:
                surely += over(min(end, start + max(gone)))
                whole += self.covers(box, start, end, 10, through)
        return longest(surely), longest(most), longest(whole)

    def gives_way(self, since, end):
        """When something that is neither the blocked app nor a cover first had LEFT of the place those two filled at this moment."""
        filled = value_at([(at, cover | blocked) for at, cover, blocked in self.cells], since) or 0
        return next((at for at, cover, blocked in self.cells if since < at < end
                     and ((cover | blocked) & filled).bit_count() < (1 - LEFT) * filled.bit_count()), None)

    def covered(self, *stretch):
        return longest(self.covers(*stretch))

    def left_behind(self, app, own):
        """What Touch Grass still covers once the blocked app is closed, on the home screen and then
        over an allowed app. Its card after a block takes no touches, and its own screen isn't a cover, so neither counts."""
        closed = next((t for t, step in self.steps if step == "closed"), self.last)
        reopened = next((t for t, step in self.steps if t > closed and step.startswith("sh am start")), self.last)
        own_screen = self.states(own)
        covered = [t for t, share in self.watched if share > 0 and not value_at(own_screen, t)]
        home = [t - closed for t in covered if closed <= t < reopened]
        over = [t - reopened for t in covered if t >= reopened]
        final = [f for f in self.frames if f.stamp <= self.last][-1]
        touched = [t for a, e, t in self.log if a == app and e == "touch" and t > reopened]
        return {"home_ms": max(home, default=0), "allowed_ms": max(over, default=0), "looks": len(self.watched),
                "allowed_shows": final.allowed, "allowed_touched": bool(touched) and self.last - touched[-1] < 1_000}
