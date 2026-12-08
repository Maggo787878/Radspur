package main

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

// fixedGPX: kleine, feste Datei – ihre ID muss in App und Server gleich sein
// (siehe android/.../GpxImportTest.kt).
const fixedGPX = `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="Zwift" xmlns="http://www.topografix.com/GPX/1/1">
<trk><name>Zwift - Watopia</name><type>VirtualRide</type><trkseg>
<trkpt lat="-11.6400000" lon="166.9500000"><ele>10.0</ele><time>2026-12-01T17:00:00Z</time></trkpt>
<trkpt lat="-11.6390000" lon="166.9500000"><ele>12.0</ele><time>2026-12-01T17:00:10Z</time></trkpt>
<trkpt lat="-11.6380000" lon="166.9500000"><ele>15.0</ele><time>2026-12-01T17:00:20Z</time></trkpt>
<trkpt lat="-11.6370000" lon="166.9500000"><ele>19.0</ele><time>2026-12-01T17:00:30Z</time></trkpt>
</trkseg></trk></gpx>`

func TestFixedGPXID(t *testing.T) {
	g, err := parseGPX(strings.NewReader(fixedGPX))
	if err != nil {
		t.Fatal(err)
	}
	tr, err := tourFromGPX(g)
	if err != nil {
		t.Fatal(err)
	}
	if sportFromGPX(g) != "zwift" {
		t.Errorf("Sport: %q", sportFromGPX(g))
	}
	t.Logf("ID der festen Datei: %s", tr.ClientID)
	if tr.ClientID != "gpx-f794cef8855e6b133d142133" {
		t.Errorf("ID geändert: %s – dann auch GpxImportTest.kt anpassen", tr.ClientID)
	}
}

func TestZwiftAndAppUploads(t *testing.T) {
	_, ts := newTestServer(t)
	admin := newBrowser(t, ts)
	admin.login("admin", adminPW)
	phone, _ := deviceLogin(t, ts, "admin", adminPW)

	// Zwift-GPX (Strava-Export: type VirtualRide, creator StravaGPX) wird erkannt
	start := time.Date(2026, 12, 1, 18, 0, 0, 0, vienna)
	zw := strings.Replace(makeGPX("VirtualRide", start, 1800, 9, -1, 0, -1), `creator="Garmin Edge 840"`, `creator="StravaGPX"`, 1)
	if c, b := upload(t, admin, zw, "sport=auto"); c != 200 {
		t.Fatalf("Zwift-Import: %d %s", c, b)
	}
	var tours []tour
	admin.json("GET", "/api/web/tours", nil, &tours)
	if tours[0].Type != "zwift" {
		t.Errorf("Zwift nicht erkannt: %q", tours[0].Type)
	}

	// Von Hand in der App (ohne Punkte) – mit Plausibilitätsprüfung
	manual := map[string]any{"clientId": "manual-app-1", "name": "Zwift Rennen", "type": "zwift", "source": "manual",
		"startTs": start.Add(-48 * time.Hour).UnixMilli(), "endTs": start.Add(-47 * time.Hour).UnixMilli(),
		"distanceM": 32000, "movingS": 3600, "maxSpeed": 0, "elevGain": 450, "points": []any{}}
	if c, b := phone.do("/api/device/tours", manual); c != 204 {
		t.Fatalf("manuell aus App: %d %s", c, b)
	}
	manual["clientId"], manual["distanceM"] = "manual-app-2", 900000.0
	c, _ := phone.do("/api/device/tours", manual)
	expect(t, "unplausible manuelle Tour aus App", c, 400)
	c, _ = phone.do("/api/device/tours", map[string]any{"clientId": "x", "type": "bike", "startTs": 1, "points": []any{}})
	expect(t, "App-Tour ohne Punkte (nicht manuell)", c, 400)

	// Gleiche GPX-Datei: erst im Web, dann aus der App → nur einmal
	if c, _ := upload(t, admin, fixedGPX, ""); c != 200 {
		t.Fatal("feste Datei im Web")
	}
	fromApp := map[string]any{"clientId": "gpx-f794cef8855e6b133d142133", "name": "Zwift - Watopia", "type": "zwift", "source": "gpx",
		"startTs": 1, "endTs": 2, "distanceM": 330, "movingS": 30, "points": []map[string]any{{"ts": 1, "lat": -11.64, "lon": 166.95}}}
	phone.do("/api/device/tours", fromApp)
	admin.json("GET", "/api/web/tours", nil, &tours)
	n := 0
	for _, x := range tours {
		if x.Name == "Zwift - Watopia" {
			n++
		}
	}
	if n != 1 {
		t.Errorf("Datei aus Web + App: %d Touren", n)
	}
	// … und umgekehrt: erst App, dann Web
	other := strings.Replace(fixedGPX, "17:00:00Z", "16:59:50Z", 1)
	g, _ := parseGPX(strings.NewReader(other))
	tr, _ := tourFromGPX(g)
	fromApp["clientId"], fromApp["name"] = tr.ClientID, "Andere Datei"
	phone.do("/api/device/tours", fromApp)
	_, body := upload(t, admin, other, "")
	if !strings.Contains(body, `"existed":true`) {
		t.Errorf("App zuerst, dann Web: %s", body)
	}

	// Statistik: Zwift getrennt
	var st struct{ Total statTotals }
	admin.json("GET", "/api/web/stats", nil, &st)
	if st.Total.ZwiftM < 32000 || st.Total.BikeM != 0 {
		t.Errorf("Statistik: %+v", st.Total)
	}
	admin.json("GET", "/api/web/stats?sport=zwift", nil, &st)
	if st.Total.Count < 2 {
		t.Errorf("Filter Zwift: %+v", st.Total)
	}
	_ = fmt.Sprint
}
