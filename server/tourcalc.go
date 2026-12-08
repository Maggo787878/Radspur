package main

import (
	"math"
	"sort"
)

// computeStats berechnet Tourwerte aus Punkten – dieselben Regeln wie TourCalculator
// in der App (siehe android/.../tracking/TourCalculator.kt):
//   - Punkte mit mehr als 20 m Ungenauigkeit verwerfen (ohne Angabe: 5 m, z. B. GPX)
//   - Sprünge verwerfen: schneller als plausibel oder viel schneller als die Doppler-Messung;
//     nach 5 solchen Punkten in Folge gilt der neue Ort (ohne Strecke)
//   - Strecke erst ab max(20 m, 3,5 × Ungenauigkeit) Abstand zum letzten gezählten Punkt
//   - Höchstgeschwindigkeit: Median über 5 Doppler-Werte; ohne Doppler (GPX) Mittel über ≥ 10 s
//   - Höhenmeter mit 5 m Hysterese
//
// kept enthält die Indizes der gezählten Punkte (bereinigte, glatte Strecke).
type calcResult struct {
	DistanceM float64
	MovingS   int64
	MaxSpeed  float64
	ElevGain  float64
	Kept      []int
}

const (
	calcMaxAcc       = 20.0
	calcDefaultAcc   = 5.0
	calcMinMoving    = 0.8
	calcMaxGapS      = 30.0
	calcJumpMinM     = 15.0
	calcJumpReset    = 5
	calcMinStepM     = 20.0
	calcStepAcc      = 3.5
	calcSpeedWindow  = 5
	calcElevHyst     = 5.0
	calcMaxSpeedBike = 25.0
	calcMaxSpeedRun  = 8.5
	calcMaxSpeedZwft = 30.0 // virtuelle Abfahrten in Zwift sind schneller als draußen
)

func pointDist(a, b tourPoint) float64 {
	return haversine(gpxPoint{lat: a.Lat, lon: a.Lon}, gpxPoint{lat: b.Lat, lon: b.Lon})
}

func computeStats(pts []tourPoint, sport string) calcResult {
	maxPlausible := calcMaxSpeedBike
	switch sport {
	case "run":
		maxPlausible = calcMaxSpeedRun
	case "zwift":
		maxPlausible = calcMaxSpeedZwft
	}
	var r calcResult
	acc := func(p tourPoint) float64 {
		if p.Acc != nil {
			return *p.Acc
		}
		return calcDefaultAcc
	}
	anchor, last := -1, -1
	rejected := 0
	var speeds []float64
	refAlt, hasRef := 0.0, false
	hasDoppler := false
	var recent []float64 // letzte Geschwindigkeiten aus Positionen (Sprungprüfung ohne Doppler)
	// für Punkte ohne Doppler: Geschwindigkeit über ≥ 10 s gemittelt
	var winIdx []int
	var winDist []float64
	cum := 0.0

	start := func(i int) {
		anchor, last, rejected = i, i, 0
		speeds = speeds[:0]
		recent = recent[:0]
		winIdx, winDist = winIdx[:0], winDist[:0]
		if pts[i].Alt != nil {
			refAlt, hasRef = *pts[i].Alt, true
		}
		r.Kept = append(r.Kept, i)
	}

	for i, p := range pts {
		if p.Lat < -90 || p.Lat > 90 || p.Lon < -180 || p.Lon > 180 || acc(p) > calcMaxAcc {
			continue
		}
		if last < 0 {
			start(i)
			continue
		}
		prev := pts[last]
		dt := float64(p.TS-prev.TS) / 1000
		if dt <= 0 {
			continue
		}
		d := pointDist(prev, p)
		implied := d / dt
		jump := implied > maxPlausible || (p.Speed != nil && d > calcJumpMinM && implied > *p.Speed*2+4)
		if !jump && p.Speed == nil && len(recent) >= 3 && d > calcJumpMinM {
			s := append([]float64(nil), recent...)
			sort.Float64s(s)
			jump = implied > s[len(s)/2]*2+4
		}
		if jump {
			if rejected++; rejected < calcJumpReset {
				continue
			}
			start(i)
			continue
		}
		rejected = 0
		if recent = append(recent, implied); len(recent) > calcSpeedWindow {
			recent = recent[1:]
		}

		speedNow := implied
		if p.Speed != nil {
			speedNow = *p.Speed
		}
		if speedNow >= calcMinMoving && dt <= calcMaxGapS {
			r.MovingS += int64(math.Max(1, math.Round(dt)))
		}

		if p.Speed != nil {
			hasDoppler = true
			speeds = append(speeds, *p.Speed)
			if len(speeds) > calcSpeedWindow {
				speeds = speeds[1:]
			}
			if len(speeds) == calcSpeedWindow {
				s := append([]float64(nil), speeds...)
				sort.Float64s(s)
				if m := s[calcSpeedWindow/2]; m <= maxPlausible && m > r.MaxSpeed {
					r.MaxSpeed = m
				}
			}
		} else if !hasDoppler {
			cum += d
			winIdx = append(winIdx, i)
			winDist = append(winDist, cum)
			for len(winIdx) > 1 && float64(p.TS-pts[winIdx[1]].TS)/1000 >= 10 {
				winIdx, winDist = winIdx[1:], winDist[1:]
			}
			if span := float64(p.TS-pts[winIdx[0]].TS) / 1000; span >= 10 {
				if v := (cum - winDist[0]) / span; v <= maxPlausible && v > r.MaxSpeed {
					r.MaxSpeed = v
				}
			}
		}

		if p.Alt != nil {
			a := *p.Alt
			switch {
			case !hasRef:
				refAlt, hasRef = a, true
			case a-refAlt > calcElevHyst:
				r.ElevGain += a - refAlt
				refAlt = a
			case refAlt-a > calcElevHyst:
				refAlt = a
			}
		}
		last = i

		an := pts[anchor]
		threshold := math.Max(calcMinStepM, math.Max(acc(p), acc(an))*calcStepAcc)
		if fa := pointDist(an, p); fa >= threshold {
			r.DistanceM += fa
			anchor = i
			r.Kept = append(r.Kept, i)
		}
	}
	r.DistanceM = math.Round(r.DistanceM)
	r.ElevGain = math.Round(r.ElevGain)
	return r
}
