package main

import (
	"fmt"
	"math"
	"math/rand"
	"testing"
)

// noisyRide: Handy-Track wie aus der App (2-s-Punkte, Genauigkeit, Doppler) mit
// GPS-Rauschen, Sprüngen auf Netzwerkpositionen und einem 80-km/h-Doppler-Ausreißer.
func noisyRide(seed int64) (pts []map[string]any, truth float64) {
	rnd := rand.New(rand.NewSource(seed))
	lat, lon, heading := 47.80, 13.04, 0.6
	t := int64(1795000000000)
	segs := []struct {
		secs     int
		v, sigma float64
	}{{900, 7, 4}, {600, 6.5, 10}, {180, 0, 3}, {1200, 7.5, 4}, {600, 6, 5}}
	i := 0
	for _, sg := range segs {
		for s := 0; s < sg.secs; s += 2 {
			heading += 0.02 * rnd.NormFloat64()
			step := sg.v * 2
			lat += step * math.Cos(heading) / 111320
			lon += step * math.Sin(heading) / (111320 * math.Cos(lat*math.Pi/180))
			truth += step
			nLat := lat + sg.sigma*rnd.NormFloat64()/111320
			nLon := lon + sg.sigma*rnd.NormFloat64()/(111320*math.Cos(lat*math.Pi/180))
			acc := sg.sigma*1.6 + rnd.Float64()*3
			speed := math.Max(0, sg.v+0.3*rnd.NormFloat64())
			if i%170 == 85 { // Netzwerkposition 40–120 m daneben
				off, dir := 40+rnd.Float64()*80, rnd.Float64()*2*math.Pi
				nLat += off * math.Cos(dir) / 111320
				nLon += off * math.Sin(dir) / (111320 * math.Cos(lat*math.Pi/180))
				acc = 18 + rnd.Float64()*2
			}
			if i == 1250 {
				speed = 22.2
			}
			pts = append(pts, map[string]any{"ts": t, "lat": nLat, "lon": nLon, "alt": 420.0, "acc": acc, "speed": speed})
			t += 2000
			i++
		}
	}
	return
}

func TestComputeStatsNoisyPhoneTrack(t *testing.T) {
	for seed := int64(1); seed <= 10; seed++ {
		raw, truth := noisyRide(seed)
		pts := make([]tourPoint, len(raw))
		for i, m := range raw {
			acc, sp, alt := m["acc"].(float64), m["speed"].(float64), m["alt"].(float64)
			pts[i] = tourPoint{TS: m["ts"].(int64), Lat: m["lat"].(float64), Lon: m["lon"].(float64), Acc: &acc, Speed: &sp, Alt: &alt}
		}
		r := computeStats(pts, "bike")
		if e := (r.DistanceM - truth) / truth * 100; math.Abs(e) > 3 {
			t.Errorf("Seed %d: Distanz %+.1f %%", seed, e)
		}
		if r.MaxSpeed*3.6 > 30 {
			t.Errorf("Seed %d: Höchstgeschwindigkeit %.0f km/h", seed, r.MaxSpeed*3.6)
		}
	}
}

func TestEditTours(t *testing.T) {
	_, ts := newTestServer(t)
	admin := newBrowser(t, ts)
	admin.login("admin", adminPW)
	anna := inviteUser(t, ts, admin, "anna", "anna-pass-123")
	phone, _ := deviceLogin(t, ts, "anna", "anna-pass-123")

	raw, truth := noisyRide(3)
	body := map[string]any{"clientId": "fahrt-3", "name": "Zickzack", "type": "bike", "startTs": raw[0]["ts"], "endTs": raw[len(raw)-1]["ts"],
		"distanceM": 29000.0, "movingS": 3300, "maxSpeed": 22.2, "elevGain": 0, "points": raw}
	if c, b := phone.do("/api/device/tours", body); c != 204 {
		t.Fatalf("Upload: %d %s", c, b)
	}
	var tours []tour
	anna.json("GET", "/api/web/tours", nil, &tours)
	id := fmt.Sprint(tours[0].ID)

	// Fremde dürfen nichts bearbeiten
	for _, p := range []string{"/trim", "/recalc", "/values"} {
		c, _ := admin.do("POST", "/api/web/tours/"+id+p, map[string]any{"from": 0, "to": 10, "distanceM": 1000, "movingS": 600})
		expect(t, "Admin bearbeitet fremde Tour "+p, c, 404)
	}

	// Neu berechnen korrigiert Distanz und Höchstgeschwindigkeit, entfernt Zickzack-Punkte
	var rc struct {
		Before, DistanceM, MaxSpeed float64
		Points                      int
	}
	anna.json("POST", "/api/web/tours/"+id+"/recalc", nil, &rc)
	if math.Abs(rc.DistanceM-truth)/truth > 0.03 || rc.MaxSpeed*3.6 > 30 || rc.Points >= len(raw) || rc.Before != 29000 {
		t.Errorf("Neu berechnen: vorher %.0f, jetzt %.0f (wahr %.0f), max %.1f km/h, %d von %d Punkten",
			rc.Before, rc.DistanceM, truth, rc.MaxSpeed*3.6, rc.Points, len(raw))
	}

	// Erneuter Upload vom Handy überschreibt die Bearbeitung nicht
	phone.do("/api/device/tours", body)
	var got tour
	anna.json("GET", "/api/web/tours/"+id, nil, &got)
	if got.DistanceM != rc.DistanceM || !got.Edited {
		t.Errorf("Handy-Upload hat Bearbeitung überschrieben: %.0f (edited=%v)", got.DistanceM, got.Edited)
	}

	// Zuschneiden: nur die erste Hälfte behalten
	half := len(got.Points) / 2
	var tr struct {
		DistanceM float64
		Points    int
	}
	anna.json("POST", "/api/web/tours/"+id+"/trim", map[string]int{"from": 0, "to": half}, &tr)
	anna.json("GET", "/api/web/tours/"+id, nil, &got)
	if tr.Points != half+1 || got.DistanceM >= rc.DistanceM*0.7 || got.EndTS != got.Points[len(got.Points)-1].TS {
		t.Errorf("Zuschneiden: %d Punkte, %.0f m (vorher %.0f)", tr.Points, got.DistanceM, rc.DistanceM)
	}
	c, _ := anna.do("POST", "/api/web/tours/"+id+"/trim", map[string]int{"from": 5, "to": 5})
	expect(t, "Zuschneiden auf einen Punkt", c, 400)

	// Werte von Hand
	ms := 9.0
	c, _ = anna.do("POST", "/api/web/tours/"+id+"/values", map[string]any{"distanceM": 12345, "movingS": 1800, "elevGain": 80, "maxSpeed": ms})
	expect(t, "Werte setzen", c, 204)
	anna.json("GET", "/api/web/tours/"+id, nil, &got)
	if got.DistanceM != 12345 || got.MovingS != 1800 || got.ElevGain != 80 || got.MaxSpeed != 9 {
		t.Errorf("Werte: %+v", got)
	}
	c, _ = anna.do("POST", "/api/web/tours/"+id+"/values", map[string]any{"distanceM": 50000, "movingS": 600, "elevGain": 0})
	expect(t, "Werte unplausibel", c, 400)
}
