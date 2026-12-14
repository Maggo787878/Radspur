package main

import (
	"encoding/json"
	"encoding/xml"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
)

// Echte BRouter-1.7.9-Antworten (Salzburg → Hallein, Profil trekking):
//   testdata/brouter_turns.geojson  format=geojson&timode=2
//   testdata/brouter_osmand.gpx     format=gpx&timode=3 (BRouters eigenes OsmAnd-Format, als Referenz)

type gpxDoc struct {
	Wpts []struct {
		Lat  float64 `xml:"lat,attr"`
		Lon  float64 `xml:"lon,attr"`
		Name string  `xml:"name"`
		Desc string  `xml:"desc"`
		Sym  string  `xml:"sym"`
	} `xml:"wpt"`
	Rte []struct {
		Lat    float64 `xml:"lat,attr"`
		Lon    float64 `xml:"lon,attr"`
		Desc   string  `xml:"desc"`
		Turn   string  `xml:"extensions>turn"`
		Offset int     `xml:"extensions>offset"`
		Time   int     `xml:"extensions>time"`
	} `xml:"rte>rtept"`
	Trk []struct {
		Lat float64 `xml:"lat,attr"`
		Lon float64 `xml:"lon,attr"`
	} `xml:"trk>trkseg>trkpt"`
}

func parseGPXDoc(t *testing.T, s string) gpxDoc {
	t.Helper()
	var d gpxDoc
	if err := xml.Unmarshal([]byte(s), &d); err != nil {
		t.Fatalf("GPX ungültig: %v\n%.300s", err, s)
	}
	return d
}

func realBrouter(t *testing.T, calls *int32) *httptest.Server {
	body, err := os.ReadFile("testdata/brouter_turns.geojson")
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if calls != nil {
			atomic.AddInt32(calls, 1)
		}
		if r.URL.Query().Get("timode") != "2" {
			http.Error(w, "ohne timode keine Hinweise", 400)
			return
		}
		w.Write(body)
	}))
	t.Cleanup(srv.Close)
	return srv
}

var salzburgHallein = [][2]float64{{47.8095, 13.0437}, {47.6830, 13.0970}}

func TestRouteTurnsExports(t *testing.T) {
	cfg := testConfig(filepath.Join(t.TempDir(), "t.db"))
	cfg.BrouterURL = realBrouter(t, nil).URL
	_, ts := startServer(t, cfg)
	b := newBrowser(t, ts)
	b.login("admin", adminPW)

	var calc routeResult
	expect(t, "berechnen", b.json("POST", "/api/web/route-calc", routeIn{Profile: "trekking", Waypoints: salzburgHallein}, &calc), 200)
	if len(calc.Track) != 366 || len(calc.Turns) != 34 {
		t.Fatalf("Strecke %d Punkte, %d Hinweise", len(calc.Track), len(calc.Turns))
	}
	if calc.Turns[0].Text == "" {
		t.Error("Hinweise ohne Text für die Anzeige")
	}
	var rb struct{ ID int64 }
	expect(t, "speichern", b.json("POST", "/api/web/routes", routeIn{Name: "Salzburg – Hallein", Profile: "trekking", Waypoints: salzburgHallein}, &rb), 200)

	// OsmAnd: gleiche Abbiegepunkte und Codes wie BRouters eigener OsmAnd-Export
	ref, _ := os.ReadFile("testdata/brouter_osmand.gpx")
	want := parseGPXDoc(t, string(ref))
	c, body := b.do("GET", fmt.Sprintf("/routes/%d/gpx?format=osmand", rb.ID), nil)
	expect(t, "OsmAnd-GPX", c, 200)
	got := parseGPXDoc(t, body)
	if len(got.Rte) != len(want.Rte) || len(got.Trk) != len(want.Trk) {
		t.Fatalf("OsmAnd: %d Routenpunkte/%d Trackpunkte, BRouter: %d/%d", len(got.Rte), len(got.Trk), len(want.Rte), len(want.Trk))
	}
	for i := range want.Rte {
		g, w := got.Rte[i], want.Rte[i]
		if g.Turn != w.Turn || g.Offset != w.Offset || fmt.Sprintf("%.5f,%.5f", g.Lat, g.Lon) != fmt.Sprintf("%.5f,%.5f", w.Lat, w.Lon) {
			t.Errorf("Routenpunkt %d: %s@%d (%.5f,%.5f), BRouter %s@%d (%.5f,%.5f)", i, g.Turn, g.Offset, g.Lat, g.Lon, w.Turn, w.Offset, w.Lat, w.Lon)
		}
		if i > 0 && i < len(want.Rte)-1 && g.Desc == "" {
			t.Errorf("Routenpunkt %d ohne Ansagetext", i)
		}
	}
	// geschätzte Zeiten: Summe ≈ Fahrzeit der Route
	sum := 0
	for _, p := range got.Rte {
		sum += p.Time
	}
	if d := sum - int(calc.TimeS); d < -60 || d > 60 {
		t.Errorf("Zeiten Summe %d s, Route %d s", sum, calc.TimeS)
	}
	if !strings.Contains(body, "<desc>Im Kreisverkehr 3. Ausfahrt nehmen</desc>") {
		t.Error("Kreisverkehr-Ansage fehlt")
	}

	// Radcomputer: Abbiegungen als Wegpunkte, genau auf der Linie, ohne „Geradeaus“
	c, body = b.do("GET", fmt.Sprintf("/routes/%d/gpx", rb.ID), nil)
	expect(t, "GPX", c, 200)
	d := parseGPXDoc(t, body)
	if len(d.Wpts) != 32 || len(d.Rte) != 0 {
		t.Fatalf("%d Wegpunkte (erwartet 32), %d Routenpunkte", len(d.Wpts), len(d.Rte))
	}
	onTrack := map[string]bool{}
	for _, p := range d.Trk {
		onTrack[fmt.Sprintf("%.6f,%.6f", p.Lat, p.Lon)] = true
	}
	for _, w := range d.Wpts {
		if !onTrack[fmt.Sprintf("%.6f,%.6f", w.Lat, w.Lon)] {
			t.Errorf("Wegpunkt %q liegt nicht auf der Strecke", w.Name)
		}
		if w.Name == "" || len([]rune(w.Name)) > 16 || w.Desc == "" || w.Name == "Geradeaus" {
			t.Errorf("Wegpunkt: %+v", w)
		}
	}
	if d.Wpts[0].Name != "Scharf links" || d.Wpts[0].Sym != "Sharp Left" {
		t.Errorf("erster Hinweis: %+v", d.Wpts[0])
	}

	// nur Strecke
	_, body = b.do("GET", fmt.Sprintf("/routes/%d/gpx?format=track", rb.ID), nil)
	if d := parseGPXDoc(t, body); len(d.Wpts) != 0 || len(d.Rte) != 0 || len(d.Trk) != 366 {
		t.Errorf("nur Strecke: %d/%d/%d", len(d.Wpts), len(d.Rte), len(d.Trk))
	}
}

// Routen von vor dem Update bekommen die Hinweise beim ersten Export nachträglich.
func TestOldRouteGetsTurnsOnExport(t *testing.T) {
	var calls int32
	cfg := testConfig(filepath.Join(t.TempDir(), "t.db"))
	cfg.BrouterURL = realBrouter(t, &calls).URL
	s, ts := startServer(t, cfg)
	b := newBrowser(t, ts)
	b.login("admin", adminPW)
	var rb struct{ ID int64 }
	b.json("POST", "/api/web/routes", routeIn{Name: "Alt", Profile: "trekking", Waypoints: salzburgHallein}, &rb)
	s.db.Exec(`UPDATE routes SET turns='' WHERE id=?`, rb.ID) // wie vor der Migration

	_, body := b.do("GET", fmt.Sprintf("/routes/%d/gpx", rb.ID), nil)
	if n := len(parseGPXDoc(t, body).Wpts); n != 32 {
		t.Errorf("nachträglich: %d Wegpunkte", n)
	}
	before := atomic.LoadInt32(&calls)
	b.do("GET", fmt.Sprintf("/routes/%d/gpx?format=osmand", rb.ID), nil)
	if atomic.LoadInt32(&calls) != before {
		t.Error("Hinweise wurden nicht gespeichert, BRouter erneut gefragt")
	}

	// BRouter weg: Export klappt trotzdem, nur ohne Hinweise
	s.db.Exec(`UPDATE routes SET turns='' WHERE id=?`, rb.ID)
	s.cfg.BrouterURL = "http://127.0.0.1:1"
	c, body := b.do("GET", fmt.Sprintf("/routes/%d/gpx", rb.ID), nil)
	if d := parseGPXDoc(t, body); c != 200 || len(d.Wpts) != 0 || len(d.Trk) != 366 {
		t.Errorf("ohne BRouter: %d, %d Wegpunkte, %d Punkte", c, len(d.Wpts), len(d.Trk))
	}
}

// Beim Kürzen für alte Garmin-Geräte bleiben die Abbiegepunkte erhalten.
func TestSimplifyKeepsTurns(t *testing.T) {
	var tr [][3]float64
	for i := 0; i < 20000; i++ {
		tr = append(tr, [3]float64{47 + float64(i)*0.00001, 13 + 0.0000001*float64(i%7), 0})
	}
	force := []int{1234, 5678, 12345, 19998}
	s := simplifyKeep(tr, 9000, force)
	if len(s) > 9000 {
		t.Fatalf("%d Punkte", len(s))
	}
	have := map[[3]float64]bool{}
	for _, p := range s {
		have[p] = true
	}
	for _, i := range force {
		if !have[tr[i]] {
			t.Errorf("Abbiegepunkt %d fehlt", i)
		}
	}
	if len(simplify(tr, 9000)) >= len(s)+len(force) {
		t.Error("ohne Pflichtpunkte nicht kürzer?")
	}
	// mehr Pflichtpunkte als erlaubt: trotzdem unter der Grenze
	many := make([]int, 6000)
	for i := range many {
		many[i] = i * 3
	}
	if n := len(simplifyKeep(tr, 9000, many)); n > 9000 {
		t.Errorf("zu viele Pflichtpunkte: %d", n)
	}
}

func TestParseTurnsRobust(t *testing.T) {
	ts := parseTurns([]any{
		[]any{2.0, 5.0, 0.0, 100.0, 90.0},
		[]any{3.0, 12.0, 0.0, 1.0, 0.0},   // off route
		[]any{4.0, 99.0, 0.0, 1.0, 0.0},   // unbekannt
		[]any{50.0, 2.0, 0.0, 1.0, -90.0}, // außerhalb
		"kaputt",
		[]any{5.0, 13.0, 2.0, 30.0, 140.0},
	}, 10)
	if len(ts) != 2 || ts[0].Cmd != "TR" || ts[1].Cmd != "RNDB" || turnText(ts[1]) != "Im Kreisverkehr 2. Ausfahrt nehmen" {
		t.Errorf("%+v", ts)
	}
	if parseTurns(nil, 10) == nil {
		t.Error("nil statt leerer Liste")
	}
}

// Routenplanung aus der App: berechnen, als GPX teilen (ohne Speichern), speichern → im Web sichtbar.
func TestDeviceRoutePlanning(t *testing.T) {
	cfg := testConfig(filepath.Join(t.TempDir(), "t.db"))
	cfg.BrouterURL = realBrouter(t, nil).URL
	_, ts := startServer(t, cfg)
	admin := newBrowser(t, ts)
	admin.login("admin", adminPW)
	inviteUser(t, ts, admin, "anna", "anna-pass-123")
	anna := newBrowser(t, ts)
	anna.login("anna", "anna-pass-123")
	mobile, _ := deviceLogin(t, ts, "anna", "anna-pass-123")

	var profiles []map[string]string
	if c := mobile.get("/api/device/route-profiles", &profiles); c != 200 || len(profiles) < 5 {
		t.Fatalf("Profile: %d %v", c, profiles)
	}
	c, body := mobile.do("/api/device/route-calc", routeIn{Profile: "gravel", Waypoints: salzburgHallein})
	var calc routeResult
	_ = json.Unmarshal([]byte(body), &calc)
	if c != 200 || len(calc.Turns) != 34 || calc.Turns[0].Text == "" || len(calc.Track) != 366 {
		t.Fatalf("Berechnung: %d, %d Hinweise", c, len(calc.Turns))
	}
	c, body = mobile.do("/api/device/route-gpx?format=osmand", routeIn{Name: "Nach Hallein", Profile: "gravel", Waypoints: salzburgHallein})
	if d := parseGPXDoc(t, body); c != 200 || len(d.Rte) != 36 || len(d.Trk) != 366 {
		t.Errorf("OsmAnd-GPX: %d, %d Routenpunkte", c, len(d.Rte))
	}
	c, body = mobile.do("/api/device/route-gpx", routeIn{Name: "Nach Hallein", Profile: "gravel", Waypoints: salzburgHallein})
	if d := parseGPXDoc(t, body); c != 200 || len(d.Wpts) != 32 {
		t.Errorf("Radcomputer-GPX: %d, %d Wegpunkte", c, len(d.Wpts))
	}
	var list []savedRoute
	anna.json("GET", "/api/web/routes", nil, &list)
	if len(list) != 0 {
		t.Fatalf("Teilen hat gespeichert: %d Routen", len(list))
	}
	c, body = mobile.do("/api/device/routes", routeIn{Name: "Nach Hallein", Profile: "gravel", Waypoints: salzburgHallein})
	if c != 200 || !strings.Contains(body, `"id"`) {
		t.Fatalf("Speichern: %d %s", c, body)
	}
	anna.json("GET", "/api/web/routes", nil, &list)
	if len(list) != 1 || list[0].Name != "Nach Hallein" || list[0].Profile != "gravel" {
		t.Errorf("im Web: %+v", list)
	}
	admin.json("GET", "/api/web/routes", nil, &list)
	if len(list) != 0 {
		t.Error("Route bei anderem Benutzer sichtbar")
	}
	// ohne Token
	if c, _ := (&phone{t: t, base: ts.URL, token: "falsch"}).do("/api/device/route-calc", routeIn{}); c != 401 {
		t.Errorf("ohne Token: %d", c)
	}
	if c, _ := mobile.do("/api/device/route-calc", routeIn{Profile: "car-fast", Waypoints: salzburgHallein}); c != 422 {
		t.Errorf("falsches Profil: %d", c)
	}
}
