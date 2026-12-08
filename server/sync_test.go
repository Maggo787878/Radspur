package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"
)

type syncResp struct {
	Now     int64
	Tours   []syncTour
	Next    string
	Deleted []string
}

func (p *phone) get(path string, out any) int {
	req, _ := http.NewRequest("GET", p.base+path, nil)
	req.Header.Set("Authorization", "Bearer "+p.token)
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		p.t.Fatal(err)
	}
	defer res.Body.Close()
	if out != nil && res.StatusCode == 200 {
		_ = json.NewDecoder(res.Body).Decode(out)
	}
	return res.StatusCode
}

func (p *phone) del(path string) int {
	req, _ := http.NewRequest("DELETE", p.base+path, nil)
	req.Header.Set("Authorization", "Bearer "+p.token)
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		p.t.Fatal(err)
	}
	res.Body.Close()
	return res.StatusCode
}

// fullSync holt alle Seiten wie die App (since − 60 s Überlappung).
func fullSync(t *testing.T, p *phone, since int64) (map[string]syncTour, []string, int64) {
	got := map[string]syncTour{}
	var first syncResp
	cursor, pages := "", 0
	for {
		var r syncResp
		if c := p.get(fmt.Sprintf("/api/device/sync?since=%d&cursor=%s", since, cursor), &r); c != 200 {
			t.Fatalf("sync: %d", c)
		}
		if pages == 0 {
			first = r
		}
		pages++
		for _, x := range r.Tours {
			if _, dup := got[x.ClientID]; dup {
				t.Errorf("Tour %s doppelt geliefert", x.ClientID)
			}
			got[x.ClientID] = x
		}
		if r.Next == "" {
			break
		}
		cursor = r.Next
	}
	return got, first.Deleted, first.Now
}

func TestSyncPagingChangesAndDeletes(t *testing.T) {
	_, ts := newTestServer(t)
	admin := newBrowser(t, ts)
	admin.login("admin", adminPW)
	anna := inviteUser(t, ts, admin, "anna", "anna-pass-123")
	phone, _ := deviceLogin(t, ts, "anna", "anna-pass-123")
	bertB := inviteUser(t, ts, admin, "bert", "bert-pass-123")
	_ = bertB
	bert, _ := deviceLogin(t, ts, "bert", "bert-pass-123")

	for i := 0; i < 120; i++ {
		b := tourBody(fmt.Sprintf("t%03d", i), fmt.Sprintf("Tour %d", i))
		if c, _ := phone.do("/api/device/tours", b); c != 204 {
			t.Fatalf("Upload %d: %d", i, c)
		}
	}
	all, _, now := fullSync(t, phone, 0)
	if len(all) != 120 {
		t.Fatalf("Erstabgleich: %d statt 120 Touren", len(all))
	}
	if all["t005"].PointCount != 2 || all["t005"].Source != "app" {
		t.Errorf("Metadaten: %+v", all["t005"])
	}

	// Änderung im Web → nur diese Tour beim nächsten Abgleich
	time.Sleep(5 * time.Millisecond)
	var list []tour
	anna.json("GET", "/api/web/tours", nil, &list)
	var id7, id8 int64
	for _, x := range list {
		switch x.ClientID {
		case "t007":
			id7 = x.ID
		case "t008":
			id8 = x.ID
		}
	}
	anna.do("PATCH", fmt.Sprintf("/api/web/tours/%d", id7), map[string]string{"name": "Umbenannt im Web", "type": "zwift"})
	anna.do("DELETE", fmt.Sprintf("/api/web/tours/%d", id8), nil)
	changed, deleted, _ := fullSync(t, phone, now-60_000)
	if c, ok := changed["t007"]; !ok || c.Name != "Umbenannt im Web" || c.Type != "zwift" {
		t.Errorf("Web-Änderung fehlt: %+v", changed["t007"])
	}
	if len(deleted) != 1 || deleted[0] != "t008" {
		t.Errorf("Web-Löschung: %v", deleted)
	}

	// Punkte bei Bedarf
	var pts []tourPoint
	if c := phone.get("/api/device/tours/t007/points", &pts); c != 200 || len(pts) != 2 {
		t.Errorf("Punkte: %d, %d", c, len(pts))
	}

	// Löschen aus der App (idempotent), Fremde dürfen nicht löschen
	expect(t, "fremdes Löschen", bert.del("/api/device/tours/t010"), 204)
	anna.json("GET", "/api/web/tours", nil, &list)
	if len(list) != 119 {
		t.Errorf("Bert hat annas Tour gelöscht: %d Touren", len(list))
	}
	expect(t, "Löschen aus App", phone.del("/api/device/tours/t010"), 204)
	expect(t, "nochmal löschen", phone.del("/api/device/tours/t010"), 204)
	_, deleted, _ = fullSync(t, phone, now-60_000)
	if len(deleted) != 2 {
		t.Errorf("Löschungen: %v", deleted)
	}
	// Bert sieht weder annas Touren noch Löschungen
	bAll, bDel, _ := fullSync(t, bert, 0)
	if len(bAll) != 0 || len(bDel) != 0 {
		t.Errorf("Bert sieht fremde Daten: %d Touren, %v", len(bAll), bDel)
	}
	expect(t, "fremde Punkte", bert.get("/api/device/tours/t007/points", nil), 404)

	// Gelöschte Tour wird erneut hochgeladen → gilt nicht mehr als gelöscht
	phone.do("/api/device/tours", tourBody("t010", "wieder da"))
	_, deleted, _ = fullSync(t, phone, now-60_000)
	for _, d := range deleted {
		if d == "t010" {
			t.Error("wieder hochgeladene Tour als gelöscht gemeldet")
		}
	}
}

func TestSyncMigrationOfExistingTours(t *testing.T) {
	s, ts := newTestServer(t)
	phone, _ := deviceLogin(t, ts, "admin", adminPW)
	phone.do("/api/device/tours", tourBody("alt", "Alte Tour"))
	// wie eine Datenbank vor dem Abgleich: updated = 0 → Migration setzt „jetzt“
	_, _ = s.db.Exec(`UPDATE tours SET updated=0`)
	if err := migrateSync(s.db); err != nil {
		t.Fatal(err)
	}
	all, _, _ := fullSync(t, phone, 0)
	if all["alt"].Updated == 0 {
		t.Errorf("Migration: updated nicht gesetzt")
	}
}
