# Generates docs/claims-graph.svg in the style of the Spring AI Agent blog diagrams.
# Usage: python3 docs/generate-graph-svg.py docs/claims-graph.svg
import sys
SANS = "Proxima Nova, Helvetica Neue, Helvetica, Arial, sans-serif"
MONO = "Roboto Mono, Menlo, monospace"
GREEN, DARK, GRAY_TXT, INK, EDGE = "#5CA830", "#1B1F23", "#6A737D", "#141717", "#4A5258"
out = []
def text(x, y, s, font, size, color, weight="normal", anchor="middle"):
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    out.append(f'<text x="{x}" y="{y}" font-family="{font}" font-size="{size}" font-weight="{weight}" fill="{color}" text-anchor="{anchor}">{s}</text>')
def rect(x, y, w, h, rx, fill, stroke="none", sw=0, dash=None):
    d = f' stroke-dasharray="{dash}"' if dash else ""
    out.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{rx}" fill="{fill}" stroke="{stroke}" stroke-width="{sw}"{d}/>')
def pill(cx, cy, label):
    rect(cx - 28, cy - 14, 56, 28, 14, DARK)
    text(cx, cy + 4.5, label, SANS, 12.5, "#FFFFFF", "bold")
def node(x, y, w, name, sig, kind, style):
    h, cx = 50, x + w / 2
    if style == "model":
        rect(x, y, w, h, 8, GREEN); c = ("#FFFFFF", "#FFFFFF", "#E3F2D6")
    elif style == "code":
        rect(x, y, w, h, 8, "#EBF0F0", "#C9D3D3", 1.5); c = (INK, GREEN, GRAY_TXT)
    else:  # human interrupt
        rect(x, y, w, h, 8, "#FFFFFF", GREEN, 2, "6 4"); c = (INK, GREEN, GRAY_TXT)
    text(cx, y + 17, name, MONO, 13, c[0], "bold")
    text(cx, y + 30.5, sig, MONO, 10.5, c[1])
    text(cx, y + 43, kind, SANS, 11, c[2])
def arrow(*pts):
    (x1, y1), (x2, y2) = pts[-2], pts[-1]
    dx, dy = (x2 > x1) - (x2 < x1), (y2 > y1) - (y2 < y1)
    line = list(pts[:-1]) + [(x2 - 8 * dx, y2 - 8 * dy)]
    out.append('<polyline points="' + " ".join(f"{a},{b}" for a, b in line) + f'" fill="none" stroke="{EDGE}" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"/>')
    bx, by = x2 - 10 * dx, y2 - 10 * dy
    if dx: tri = [(x2, y2), (bx, by + 5), (bx, by - 5)]
    else: tri = [(x2, y2), (bx - 5, by), (bx + 5, by)]
    out.append('<polygon points="' + " ".join(f"{a},{b}" for a, b in tri) + f'" fill="{EDGE}"/>')
def label(x, y, s, anchor="middle"):
    text(x, y, s, SANS, 11.5, GRAY_TXT, anchor=anchor)

T = 34          # space for the header
CY = T + 60     # main row centre line
W, H = 924, T + 340

# Header: the orchestrator itself
text(0, 14, "claimsAdjudicator", MONO, 12, INK, "bold", "start")
text(132, 14, "GraphAgent, no model of its own", SANS, 11.5, GRAY_TXT, anchor="start")
text(312, 14, "IntakeRequest → Settlement", MONO, 10.5, GREEN, anchor="start")

pill(28, CY, "START")

# Intake + missing-info loop
node(76, T + 35, 190, "intake", "IntakeRequest → IntakeResult", "subagent, model call", "model")
node(76, T + 145, 190, "askClaimant", "IntakeResult → IntakeRequest", "claimant, interrupt", "human")

# Parallel assessments
AX, AW = 330, 280
rect(AX, T + 0, AW, 276, 10, "#F6F8F8", "#D5DDDD", 1.2)
text(AX + 12, T + 15, "assess", MONO, 12, INK, "bold", "start")
text(AX + 62, T + 15, "parallel", SANS, 11.5, GRAY_TXT, anchor="start")
text(AX + 112, T + 15, "Claim → ClaimAssessment", MONO, 10.5, GREEN, anchor="start")
branches = [("claim", "Claim → Claim", "pass-through, plain Java", "code"),
            ("coverage", "Claim → CoverageAssessment", "subagent + lookupPolicy tool", "model"),
            ("fraud", "Claim → FraudAssessment", "subagent + priorClaims tool", "model"),
            ("damage", "Claim → DamageEstimate", "ChatClientAgent in a subgraph", "model")]
for i, b in enumerate(branches):
    node(AX + 12, T + 24 + 58 * i, AW - 24, *b)
text(AX + AW / 2, T + 266, "SelectionPolicy.all() + combiner", MONO, 10.5, GRAY_TXT)

# Adjudication, review, settlement
RX, RW = 650, 210
RC = RX + RW / 2
node(RX, T + 35, RW, "adjudicate", "ClaimAssessment → Adjudication", "subagent, model call", "model")
node(RX, T + 145, RW, "humanReview", "Adjudication → FinalDecision", "adjuster, interrupt", "human")
node(RX, T + 225, RW, "settle", "FinalDecision → Settlement", "letter-writer subagent", "model")
pill(RC, T + 319, "END")

# Edges
arrow((56, CY), (76, CY))
arrow((130, T + 85), (130, T + 145)); label(138, T + 118, "incomplete", "start")
arrow((212, T + 145), (212, T + 85)); label(220, T + 118, "answer", "start")
arrow((266, CY), (AX, CY)); label(298, CY - 7, "complete")
arrow((AX + AW, CY), (RX, CY))
arrow((RC, T + 85), (RC, T + 145)); label(RC + 8, T + 118, "needs review", "start")
arrow((RC, T + 195), (RC, T + 225))
arrow((RX + RW, CY), (RX + RW + 24, CY), (RX + RW + 24, T + 250), (RX + RW, T + 250)); label(RX + RW + 30, T + 160, "auto", "start")
arrow((RC, T + 275), (RC, T + 305))

# Legend
LY = T + 236
rect(0, LY, 18, 12, 3, GREEN); label(26, LY + 10, "calls a model", "start")
rect(0, LY + 22, 18, 12, 3, "#EBF0F0", "#C9D3D3", 1.5); label(26, LY + 32, "plain Java, no model", "start")
rect(0, LY + 44, 18, 12, 3, "#FFFFFF", GREEN, 1.5, "3 2"); label(26, LY + 54, "human interrupt, resumed with a typed answer", "start")

# Padding around the whole drawing: the content is drawn from (0, 0), then shifted
PAD = 20
SW, SH = W + 2 * PAD, H + 2 * PAD
svg = [f'<?xml version="1.0" encoding="UTF-8"?>',
       f'<svg xmlns="http://www.w3.org/2000/svg" width="{SW}" height="{SH}" viewBox="0 0 {SW} {SH}">',
       f'  <rect width="{SW}" height="{SH}" fill="#FFFFFF"/>',
       f'  <g transform="translate({PAD},{PAD})">'] + ["    " + o for o in out] + ["  </g>", "</svg>", ""]
open(sys.argv[1], "w").write("\n".join(svg))
