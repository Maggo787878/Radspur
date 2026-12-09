package main

import (
	"fmt"
	"math"
	"strings"
)

// ---------- Abbiegehinweise (BRouter „voicehints“) ----------
//
// BRouter liefert pro Abbiegung [Punktindex, Befehl, Ausfahrt, Distanz bis zum nächsten Hinweis, Winkel].
// Daraus entstehen
//   - Wegpunkte im GPX für den Radcomputer (Garmin, Wahoo, … zeigen und melden sie an),
//   - eine Route mit OsmAnd-Abbiegeanweisungen für die Sprachansage am Handy.

type turn struct {
	Idx   int     `json:"i"`              // Index im Streckenverlauf
	Cmd   string  `json:"cmd"`            // C, TL, TSLL, … (BRouter-Kürzel)
	Exit  int     `json:"exit,omitempty"` // Kreisverkehr: Ausfahrt
	Angle int     `json:"angle"`
	Next  float64 `json:"next"`           // Meter bis zum nächsten Hinweis
	Text  string  `json:"text,omitempty"` // nur für die Anzeige, wird nicht gespeichert
}

// BRouter-JSON-Befehlsnummern (VoiceHint.getJsonCommandIndex, mit timode=2).
var turnCmds = map[int]string{1: "C", 2: "TL", 3: "TSLL", 4: "TSHL", 5: "TR", 6: "TSLR", 7: "TSHR", 8: "KL", 9: "KR",
	10: "TLU", 11: "TRU", 12: "OFFR", 13: "RNDB", 14: "RNLB", 15: "TU", 16: "BL", 17: "EL", 18: "ER"}

// parseTurns liest die voicehints aus den GeoJSON-Eigenschaften; ungültige Einträge werden übersprungen.
func parseTurns(v any, trackLen int) []turn {
	list, _ := v.([]any)
	out := []turn{}
	for _, e := range list {
		a, ok := e.([]any)
		if !ok || len(a) < 5 {
			continue
		}
		n := func(i int) float64 { f, _ := a[i].(float64); return f }
		cmd, ok := turnCmds[int(n(1))]
		idx := int(n(0))
		if !ok || cmd == "OFFR" || idx <= 0 || idx >= trackLen {
			continue
		}
		out = append(out, turn{Idx: idx, Cmd: cmd, Exit: int(n(2)), Angle: int(math.Round(n(4))), Next: math.Round(n(3))})
	}
	return out
}

// turnText: Ansage auf Deutsch, z. B. „Rechts abbiegen“ oder „Im Kreisverkehr 3. Ausfahrt nehmen“.
func turnText(t turn) string {
	switch t.Cmd {
	case "RNDB", "RNLB":
		if t.Exit > 0 {
			return fmt.Sprintf("Im Kreisverkehr %d. Ausfahrt nehmen", t.Exit)
		}
		return "In den Kreisverkehr"
	}
	return map[string]string{"C": "Geradeaus weiter", "TL": "Links abbiegen", "TSLL": "Leicht links abbiegen",
		"TSHL": "Scharf links abbiegen", "TR": "Rechts abbiegen", "TSLR": "Leicht rechts abbiegen", "TSHR": "Scharf rechts abbiegen",
		"KL": "Links halten", "KR": "Rechts halten", "TLU": "Wenden", "TRU": "Wenden", "TU": "Wenden",
		"BL": "Querfeldein weiter", "EL": "Links ausfahren", "ER": "Rechts ausfahren"}[t.Cmd]
}

// turnShort: kurzer Name für das Radcomputer-Display (viele Geräte zeigen nur ~15 Zeichen).
func turnShort(t turn) string {
	switch t.Cmd {
	case "RNDB", "RNLB":
		if t.Exit > 0 {
			return fmt.Sprintf("Kreisel %d. Ausf.", t.Exit)
		}
		return "Kreisverkehr"
	}
	return map[string]string{"C": "Geradeaus", "TL": "Links", "TSLL": "Leicht links", "TSHL": "Scharf links",
		"TR": "Rechts", "TSLR": "Leicht rechts", "TSHR": "Scharf rechts", "KL": "Links halten", "KR": "Rechts halten",
		"TLU": "Wenden", "TRU": "Wenden", "TU": "Wenden", "BL": "Querfeldein", "EL": "Links raus", "ER": "Rechts raus"}[t.Cmd]
}

// turnSym: Kurspunkt-Typ, wie ihn Garmin (FIT) und andere kennen.
func turnSym(t turn) string {
	return map[string]string{"TL": "Left", "TSLL": "Slight Left", "TSHL": "Sharp Left", "TR": "Right", "TSLR": "Slight Right",
		"TSHR": "Sharp Right", "KL": "Left Fork", "KR": "Right Fork", "EL": "Left Fork", "ER": "Right Fork", "C": "Straight",
		"TLU": "U-Turn", "TRU": "U-Turn", "TU": "U-Turn"}[t.Cmd]
}

// osmandCmd: Abbiegecode für OsmAnd (wie BRouter ihn im OsmAnd-Format schreibt).
func osmandCmd(t turn) string {
	switch t.Cmd {
	case "RNDB", "RNLB":
		return fmt.Sprintf("%s%d", t.Cmd, t.Exit)
	case "TLU":
		return "TU"
	case "EL":
		return "KL"
	case "ER":
		return "KR"
	}
	return t.Cmd
}

// cueTurns: Hinweise für den Radcomputer – „Geradeaus“ und Luftlinie würden nur Fehlalarme erzeugen.
func cueTurns(ts []turn) []turn {
	out := make([]turn, 0, len(ts))
	for _, t := range ts {
		if t.Cmd != "C" && t.Cmd != "BL" {
			out = append(out, t)
		}
	}
	return out
}

func withText(ts []turn) []turn {
	out := make([]turn, len(ts))
	for i, t := range ts {
		t.Text = turnText(t)
		out[i] = t
	}
	return out
}

func trackDist(a, b [3]float64) float64 {
	return haversine(gpxPoint{lat: a[0], lon: a[1]}, gpxPoint{lat: b[0], lon: b[1]})
}

// writeOsmandRoute schreibt <rte> mit OsmAnd-Erweiterungen; offset verweist auf den Punkt im <trk>,
// der deshalb ungekürzt folgen muss. time = geschätzte Sekunden bis zum nächsten Hinweis.
func writeOsmandRoute(b *strings.Builder, track [][3]float64, turns []turn, totalTimeS int64, totalDistM float64) {
	if len(track) < 2 {
		return
	}
	cum := make([]float64, len(track))
	for i := 1; i < len(track); i++ {
		cum[i] = cum[i-1] + trackDist(track[i-1], track[i])
	}
	speed := 0.0
	if totalTimeS > 0 && totalDistM > 0 {
		speed = totalDistM / float64(totalTimeS)
	}
	type rp struct {
		idx        int
		desc, code string
		angle      int
		hasTurn    bool
	}
	pts := []rp{{idx: 0, desc: "Start"}}
	for _, t := range turns {
		pts = append(pts, rp{idx: t.Idx, desc: turnText(t), code: osmandCmd(t), angle: t.Angle, hasTurn: true})
	}
	pts = append(pts, rp{idx: len(track) - 1, desc: "Ziel"})
	b.WriteString("<rte>\n")
	for i, p := range pts {
		secs := 0
		if i+1 < len(pts) && speed > 0 {
			secs = int(math.Round((cum[pts[i+1].idx] - cum[p.idx]) / speed))
		}
		q := track[p.idx]
		fmt.Fprintf(b, `<rtept lat="%.6f" lon="%.6f"><desc>%s</desc><extensions><time>%d</time>`, q[0], q[1], xmlEscape(p.desc), secs)
		if p.hasTurn {
			fmt.Fprintf(b, `<turn>%s</turn><turn-angle>%d</turn-angle>`, p.code, p.angle)
		}
		fmt.Fprintf(b, "<offset>%d</offset></extensions></rtept>\n", p.idx)
	}
	b.WriteString("</rte>\n")
}
