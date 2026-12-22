package com.example.travelapp;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.text.Html;
import android.text.TextUtils;
import android.util.AtomicFile;
import android.util.Log;

import com.example.travelapp.TravelCatalog.Environment;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

final class WikiCatalog {
    private static final String WIKIPEDIA = "https://ru.wikipedia.org/w/api.php";
    private static final String WIKIDATA = "https://www.wikidata.org/w/api.php";
    private static final String COMMONS = "https://commons.wikimedia.org/w/api.php";
    private static final String AGENT = "TravelAppEdu/1.0 (Android travel catalog; com.example.travelapp)";
    private static final String TAG = "WikiCatalog";
    private static final int MAX_ITEMS = 160;
    private static final long IMAGE_BUDGET = 24 * 1024 * 1024;
    private static final String ARTICLE_FIELDS = "coordinates|extracts|pageprops|pageimages";
    private static final Set<String> CITY_TYPES = new HashSet<>(Arrays.asList(
            "Q515", "Q3957", "Q1549591", "Q7930989", "Q1637706", "Q5119"));
    private static final Set<String> INDOOR_TYPES = new HashSet<>(Arrays.asList(
            "Q33506", "Q207694", "Q17431399", "Q41253"));
    private static final Set<String> OUTDOOR_TYPES = new HashSet<>(Arrays.asList(
            "Q22698", "Q46169", "Q194195", "Q1107656"));
    private static final Set<String> OTHER_PLACE_TYPES = new HashSet<>(Arrays.asList(
            "Q23413", "Q1785071", "Q2977", "Q16970", "Q44539", "Q5003624", "Q4989906", "Q570116"));

    static final class Item {
        final String id, title, summary, address, region, photoUrl, photoPage, photoAuthor, photoLicense, licenseUrl;
        final double lat, lon;
        final Environment environment;
        final int pageId;
        final String parentId;
        final File savedPhoto;
        final List<String> nearbyIds;

        Item(JSONObject data) { this(data, null); }

        Item(JSONObject data, File savedPhoto) {
            this.savedPhoto = savedPhoto;
            id = data.optString("id");
            pageId = data.optInt("page");
            title = data.optString("title");
            summary = data.optString("summary");
            address = data.optString("address");
            region = data.optString("region");
            lat = data.optDouble("lat");
            lon = data.optDouble("lon");
            environment = Environment.valueOf(data.optString("setting", Environment.UNKNOWN.name()));
            parentId = data.optString("parent");
            boolean checked = data.optBoolean("photosResolved");
            photoUrl = checked ? data.optString("photo") : "";
            photoPage = checked ? data.optString("photoPage") : "";
            photoAuthor = checked ? data.optString("artist") : "";
            photoLicense = checked ? data.optString("license") : "";
            licenseUrl = checked ? data.optString("licenseUrl") : "";
            List<String> ids = new ArrayList<>();
            JSONArray nearby = data.optJSONArray("nearby");
            if (nearby != null) {
                for (int i = 0; i < nearby.length(); i++) ids.add(nearby.optString(i));
            }
            nearbyIds = Collections.unmodifiableList(ids);
        }

        boolean isCity() { return id.startsWith("wiki_c_"); }

        boolean hasCoordinates() {
            return Double.isFinite(lat) && Double.isFinite(lon)
                    && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
        }

        String article() { return "https://ru.wikipedia.org/?curid=" + pageId; }
    }

    private final File directory;
    private final AtomicFile file;
    private final LinkedHashMap<String, JSONObject> items = new LinkedHashMap<>();
    private boolean opened;
    private long nextRequestAt;

    WikiCatalog(Context context) {
        this(new File(context.getCacheDir(), "wiki-catalog-v1"));
    }

    WikiCatalog(File directory) {
        this.directory = directory;
        file = new AtomicFile(new File(directory, "items.json"));
    }

    List<Item> snapshot() {
        open();
        List<Item> copy = new ArrayList<>();
        for (JSONObject value : items.values()) copy.add(new Item(value));
        return copy;
    }

    List<Item> search(String text) throws IOException, JSONException {
        open();
        List<JSONObject> pages = articles("generator", "search", "gsrnamespace", "0", "gsrlimit", "12",
                "gsrsearch", text);
        Map<String, JSONObject> claims = claims(pages, false);
        List<JSONObject> result = new ArrayList<>();
        pages.sort(Comparator.comparingInt(page -> page.optInt("index", Integer.MAX_VALUE)));
        for (JSONObject page : pages) {
            if (result.size() == 6) break;
            JSONObject claim = claims.get(wikidataId(page));
            if (!validPage(page) || !hasLocation(page)) continue;
            boolean city = isCity(claim);
            if (!city && (!isAttraction(page, claim) || !TravelCatalog.contains(text, page.optString("title")))) continue;
            result.add(convert(page, claim, city, ""));
        }
        enrichAddresses(result);
        enrichPhotos(result);
        putAll(result);
        save();
        List<Item> cities = new ArrayList<>();
        for (JSONObject data : result) cities.add(new Item(data));
        return cities;
    }

    void loadNearby(Item city) throws IOException, JSONException {
        open();
        if (!city.hasCoordinates()) return;
        JSONObject cached = items.get(city.id);
        if (cached != null && System.currentTimeMillis() - cached.optLong("nearbyAt") < 24 * 60 * 60 * 1000L
                && city.nearbyIds.stream().allMatch(items::containsKey)) return;
        List<JSONObject> pages = new ArrayList<>();
        IOException geoError = null;
        IOException linksError = null;
        String coordinates = String.format(Locale.ROOT, "%.4f|%.4f", city.lat, city.lon);
        try {
            JSONArray results = api(request(WIKIPEDIA, "query").appendQueryParameter("list", "geosearch")
                    .appendQueryParameter("gscoord", coordinates).appendQueryParameter("gsradius", "8500")
                    .appendQueryParameter("gslimit", "40").appendQueryParameter("gsnamespace", "0"))
                    .getJSONObject("query").optJSONArray("geosearch");
            if (results != null && results.length() != 0) {
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < results.length(); i++) ids.add(results.getJSONObject(i).getString("pageid"));
                pages.addAll(articles("pageids", TextUtils.join("|", ids)));
            }
        } catch (IOException error) {
            geoError = error;
            Log.d(TAG, "Geosearch unavailable; checking the city's article links", error);
        }
        if (pages.stream().filter(page -> attractionTitle(page.optString("title"))).count() < 5) {
            try {
                Set<Integer> ids = new HashSet<>();
                for (JSONObject page : pages) ids.add(page.optInt("pageid"));
                for (JSONObject place : linkedPlaces(city)) {
                    if (ids.add(place.optInt("pageid"))) pages.add(place);
                }
            } catch (IOException alternative) {
                linksError = alternative;
                Log.d(TAG, "City article links unavailable", alternative);
            }
        }
        Map<String, JSONObject> claims = claims(pages, true);
        pages.sort(Comparator.comparingInt(WikiCatalog::placePriority)
                .thenComparingDouble(page -> distanceSquared(page, city)));
        List<JSONObject> result = new ArrayList<>();
        JSONArray ids = new JSONArray();
        for (JSONObject page : pages) {
            if (result.size() == 10) break;
            JSONObject claim = claims.get(wikidataId(page));
            if (!validPage(page) || !hasLocation(page) || page.optInt("pageid") == city.pageId
                    || isCity(claim) || !isAttraction(page, claim)) continue;
            JSONObject item = convert(page, claim, false, city.id);
            result.add(item);
            ids.put(item.getString("id"));
        }
        if (result.isEmpty() && (geoError != null || linksError != null)) {
            throw geoError != null ? geoError : linksError;
        }
        enrichAddresses(result);
        enrichPhotos(result);
        putAll(result);
        if (cached != null) {
            cached.put("nearby", ids).put("nearbyAt", System.currentTimeMillis());
            putAll(Collections.singletonList(cached));
        }
        save();
    }

    void restoreFavorites(Set<String> ids) throws IOException, JSONException {
        open();
        List<String> missing = new ArrayList<>();
        for (String id : ids) if (isWikiId(id) && !items.containsKey(id)) missing.add(id);
        for (int start = 0; start < missing.size(); start += 10) {
            List<String> batch = missing.subList(start, Math.min(missing.size(), start + 10));
            List<String> pageIds = new ArrayList<>();
            for (String id : batch) pageIds.add(id.substring(7));
            List<JSONObject> pages = articles("pageids", TextUtils.join("|", pageIds));
            Map<String, JSONObject> claims = claims(pages, true);
            List<JSONObject> result = new ArrayList<>();
            for (JSONObject page : pages) {
                if (!validPage(page)) continue;
                String requestedCity = "wiki_c_" + page.optInt("pageid");
                boolean city = batch.contains(requestedCity);
                result.add(convert(page, claims.get(wikidataId(page)), city, ""));
            }
            enrichAddresses(result);
            enrichPhotos(result);
            putAll(result);
            save();
        }
    }

    static boolean isWikiId(String id) { return id != null && id.matches("wiki_[cp]_[1-9][0-9]{0,9}"); }

    private List<JSONObject> articles(String... args) throws IOException, JSONException {
        Uri.Builder uri = request(WIKIPEDIA, "query").appendQueryParameter("prop", ARTICLE_FIELDS)
                .appendQueryParameter("coprimary", "primary").appendQueryParameter("exintro", "1")
                .appendQueryParameter("explaintext", "1").appendQueryParameter("exchars", "420")
                .appendQueryParameter("exlimit", "max").appendQueryParameter("piprop", "name")
                .appendQueryParameter("pilicense", "free").appendQueryParameter("pilimit", "max")
                .appendQueryParameter("ppprop", "wikibase_item|disambiguation");
        for (int i = 0; i < args.length; i += 2) uri.appendQueryParameter(args[i], args[i + 1]);
        return pages(api(uri));
    }

    private Map<String, JSONObject> claims(List<JSONObject> pages, boolean optional) throws IOException, JSONException {
        List<String> ids = new ArrayList<>();
        for (JSONObject page : pages) {
            if (!wikidataId(page).isEmpty()) ids.add(wikidataId(page));
        }
        Map<String, JSONObject> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        try {
            JSONObject entities = api(request(WIKIDATA, "wbgetentities")
                    .appendQueryParameter("ids", TextUtils.join("|", ids))
                    .appendQueryParameter("props", "claims")).optJSONObject("entities");
            if (entities != null) {
                for (String id : ids) {
                    JSONObject entity = entities.optJSONObject(id);
                    if (entity != null) result.put(id, entity.optJSONObject("claims"));
                }
            }
        } catch (IOException | JSONException error) {
            if (!optional) throw error;
            Log.w(TAG, "Wikidata enrichment unavailable", error);
        }
        return result;
    }

    private static boolean validPage(JSONObject page) {
        JSONObject props = page.optJSONObject("pageprops");
        return page.optInt("pageid") > 0 && !page.optString("title").isEmpty()
                && (props == null || !props.has("disambiguation"));
    }

    private static boolean hasLocation(JSONObject page) {
        JSONObject coords = first(page.optJSONArray("coordinates"));
        return coords != null && Double.isFinite(coords.optDouble("lat")) && Double.isFinite(coords.optDouble("lon"));
    }

    private static double distanceSquared(JSONObject page, Item city) {
        JSONObject coords = first(page.optJSONArray("coordinates"));
        if (coords == null) return Double.MAX_VALUE;
        double north = coords.optDouble("lat") - city.lat;
        double east = (coords.optDouble("lon") - city.lon) * Math.cos(Math.toRadians(city.lat));
        return north * north + east * east;
    }

    private static int placePriority(JSONObject page) {
        return priorityName(page.optString("title").toLowerCase(Locale.ROOT));
    }

    private static int priorityName(String title) {
        if (title.contains("музей") || title.contains("кремль") || title.contains("парк")) return 0;
        if (title.contains("башня") || title.contains("ворота")) return 2;
        return 1;
    }

    private static String wikidataId(JSONObject page) {
        JSONObject props = page.optJSONObject("pageprops");
        return props == null ? "" : props.optString("wikibase_item");
    }

    private static boolean isCity(JSONObject claim) { return hasType(claim, CITY_TYPES); }

    private List<JSONObject> linkedPlaces(Item city) throws IOException, JSONException {
        List<JSONObject> articles = pages(api(request(WIKIPEDIA, "query")
                .appendQueryParameter("pageids", String.valueOf(city.pageId)).appendQueryParameter("prop", "links")
                .appendQueryParameter("plnamespace", "0").appendQueryParameter("pllimit", "max")));
        JSONArray links = articles.isEmpty() ? null : articles.get(0).optJSONArray("links");
        if (links == null) return Collections.emptyList();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < links.length(); i++) {
            JSONObject link = links.optJSONObject(i);
            String name = link == null ? "" : link.optString("title");
            if (!name.contains("|") && attractionTitle(name)) names.add(name);
        }
        names.sort(Comparator.comparingInt(name -> priorityName(name.toLowerCase(Locale.ROOT))));
        if (names.isEmpty()) return Collections.emptyList();
        List<JSONObject> nearby = articles("titles", TextUtils.join("|", names.subList(0, Math.min(24, names.size()))));
        nearby.removeIf(place -> !hasLocation(place) || distanceSquared(place, city) > 0.13);
        return nearby;
    }

    private static boolean attractionTitle(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*(музей|галерея|театр|набережная|сквер|парк|храм|церковь|собор|монастырь|кремль|замок|усадьба|дворец|памятник|монумент|башня|ансамбль).*");
    }

    private static boolean isAttraction(JSONObject page, JSONObject claim) {
        String title = page.optString("title").toLowerCase(Locale.ROOT);
        return setting(title, claim) != Environment.UNKNOWN || hasType(claim, OTHER_PLACE_TYPES)
                || attractionTitle(title);
    }

    private static Environment setting(String title, JSONObject claim) {
        if (title.contains("под открытым небом") || title.contains("ботанический сад")
                || title.contains("набережная")) return Environment.OUTDOOR;
        if (title.contains("летний театр") || title.contains("музей-заповедник")
                || title.contains("музей-усадьба")) return Environment.UNKNOWN;
        boolean indoor = hasType(claim, INDOOR_TYPES) || title.matches(".*\\b(музей|галерея|театр|планетарий)\\b.*");
        boolean outdoor = hasType(claim, OUTDOOR_TYPES) || title.matches(".*\\b(парк|сквер)\\b.*");
        if (indoor == outdoor) return Environment.UNKNOWN;
        return indoor ? Environment.INDOOR : Environment.OUTDOOR;
    }

    private static boolean hasType(JSONObject claim, Set<String> types) {
        JSONArray values = claim == null ? null : claim.optJSONArray("P31");
        if (values == null) return false;
        for (int i = 0; i < values.length(); i++) {
            Object value = claimValue(values.optJSONObject(i));
            if (value instanceof JSONObject && types.contains(((JSONObject) value).optString("id"))) return true;
        }
        return false;
    }

    private static Object claimValue(JSONObject statement) {
        if (statement == null || "deprecated".equals(statement.optString("rank"))) return null;
        JSONObject main = statement.optJSONObject("mainsnak");
        JSONObject data = main == null ? null : main.optJSONObject("datavalue");
        return data == null ? null : data.opt("value");
    }

    private static String claimAddress(JSONObject claims) {
        if (claims == null) return "";
        String alternative = "";
        for (String property : Arrays.asList("P6375", "P969")) {
            JSONArray values = claims.optJSONArray(property);
            if (values == null) continue;
            for (int i = 0; i < values.length(); i++) {
                Object value = claimValue(values.optJSONObject(i));
                if (value instanceof JSONObject) {
                    JSONObject address = (JSONObject) value;
                    if ("ru".equals(address.optString("language"))) return address.optString("text");
                    if (alternative.isEmpty()) alternative = address.optString("text");
                } else if (value instanceof String && alternative.isEmpty()) alternative = (String) value;
            }
        }
        return alternative;
    }

    private JSONObject convert(JSONObject page, JSONObject claims, boolean city, String parent) throws JSONException {
        int pageId = page.getInt("pageid");
        String id = "wiki_" + (city ? "c_" : "p_") + pageId;
        JSONObject old = items.get(id);
        String title = page.getString("title");
        JSONObject result = new JSONObject().put("id", id).put("page", pageId).put("title", title)
                .put("summary", page.optString("extract").trim()).put("wikidata", wikidataId(page))
                .put("parent", parent).put("address", city ? "" : claimAddress(claims))
                .put("adminArea", city ? administrativeArea(claims) : "")
                .put("setting", (city ? Environment.UNKNOWN : setting(title.toLowerCase(Locale.ROOT), claims)).name())
                .put("imageName", page.optString("pageimage"));
        JSONObject coordinate = first(page.optJSONArray("coordinates"));
        if (coordinate != null && hasLocation(page)) {
            result.put("lat", coordinate.getDouble("lat")).put("lon", coordinate.getDouble("lon"));
        }
        if (old != null) {
            for (String key : Arrays.asList("nearby", "nearbyAt")) {
                if (old.has(key)) result.put(key, old.get(key));
            }
            if (old.optBoolean("photosResolved") && result.optString("imageName").equals(old.optString("imageName"))) {
                for (String key : Arrays.asList("photo", "photoPage", "artist", "license", "licenseUrl", "photosResolved")) {
                    if (old.has(key)) result.put(key, old.get(key));
                }
            }
            if (result.optString("address").isEmpty()) result.put("address", old.optString("address"));
            if (city && old.has("region")) result.put("region", old.getString("region"));
            if (parent.isEmpty()) result.put("parent", old.optString("parent"));
        }
        return result;
    }

    private static String administrativeArea(JSONObject claims) {
        JSONArray values = claims == null ? null : claims.optJSONArray("P131");
        if (values == null) return "";
        for (int i = 0; i < values.length(); i++) {
            JSONObject claim = values.optJSONObject(i);
            if (claim == null || "deprecated".equals(claim.optString("rank"))) continue;
            JSONObject snak = claim.optJSONObject("mainsnak");
            JSONObject data = snak == null ? null : snak.optJSONObject("datavalue");
            JSONObject value = data == null ? null : data.optJSONObject("value");
            String id = value == null ? "" : value.optString("id");
            if (id.matches("Q[0-9]+")) return id;
        }
        return "";
    }

    private void enrichRegions(List<JSONObject> records) {
        Set<String> missing = new HashSet<>();
        for (JSONObject record : records) {
            String id = record.optString("adminArea");
            if (!id.isEmpty() && record.optString("region").isEmpty()) missing.add(id);
        }
        if (missing.isEmpty()) return;
        try {
            JSONObject entities = api(request(WIKIDATA, "wbgetentities")
                    .appendQueryParameter("ids", TextUtils.join("|", missing))
                    .appendQueryParameter("props", "labels").appendQueryParameter("languages", "ru"))
                    .optJSONObject("entities");
            if (entities == null) return;
            for (JSONObject record : records) {
                JSONObject entity = entities.optJSONObject(record.optString("adminArea"));
                JSONObject labels = entity == null ? null : entity.optJSONObject("labels");
                JSONObject label = labels == null ? null : labels.optJSONObject("ru");
                if (label != null) record.put("region", label.optString("value"));
            }
        } catch (IOException | JSONException error) {
            Log.d(TAG, "Regional labels unavailable", error);
        }
    }

    private void enrichAddresses(List<JSONObject> records) {
        enrichRegions(records);
        List<String> missing = new ArrayList<>();
        for (JSONObject record : records) {
            if (record.optString("id").startsWith("wiki_p_") && record.optString("address").isEmpty()) {
                missing.add(record.optString("page"));
            }
        }
        if (missing.isEmpty()) return;
        try {
            Map<Integer, String> addresses = new HashMap<>();
            for (JSONObject article : pages(api(request(WIKIPEDIA, "query")
                    .appendQueryParameter("pageids", TextUtils.join("|", missing))
                    .appendQueryParameter("prop", "revisions").appendQueryParameter("rvprop", "content")
                    .appendQueryParameter("rvslots", "main")))) {
                JSONObject rev = first(article.optJSONArray("revisions"));
                JSONObject slots = rev == null ? null : rev.optJSONObject("slots");
                JSONObject main = slots == null ? null : slots.optJSONObject("main");
                String address = main == null ? "" : addressFromTemplate(main.optString("content"));
                if (!address.isEmpty()) addresses.put(article.optInt("pageid"), address);
            }
            for (JSONObject record : records) {
                String address = addresses.get(record.optInt("page"));
                if (address != null) record.put("address", address);
            }
        } catch (IOException | JSONException error) {
            Log.w(TAG, "Article addresses unavailable", error);
        }
    }

    private static String addressFromTemplate(String wiki) {
        java.util.regex.Matcher value = java.util.regex.Pattern.compile(
                "(?im)^\\s*\\|\\s*адрес(?: музея)?\\s*=\\s*([^\\r\\n]+)").matcher(wiki);
        if (!value.find()) return "";
        String address = value.group(1).replaceAll("<[^>]+>", "")
                .replaceAll("\\[\\[(?:[^\\]|]+\\|)?([^\\]]+)\\]\\]", "$1")
                .replace("&nbsp;", " ").replace("''", "").trim();
        if (address.isEmpty() || address.length() > 200 || address.contains("{") || address.contains("[")) return "";
        return address;
    }

    void saveOfflineGuide(String owner, String cityId, OfflineGuides destination) throws IOException, JSONException {
        open();
        JSONObject record = items.get(cityId);
        if (record == null) {
            restoreFavorites(Collections.singleton(cityId));
            record = items.get(cityId);
        }
        if (record == null) throw new IOException("Guide unavailable");
        Item city = new Item(record);
        try {
            loadNearby(city);
        } catch (IOException | JSONException error) {
            Log.d(TAG, "Saving available parts of a guide", error);
        }
        record = items.get(cityId);
        if (record == null) throw new IOException("Guide unavailable");
        List<JSONObject> contents = new ArrayList<>();
        contents.add(record);
        JSONArray places = record.optJSONArray("nearby");
        boolean havePlaces = places != null;
        if (places != null) {
            for (int i = 0; i < places.length(); i++) {
                JSONObject place = items.get(places.optString(i));
                if (place != null) contents.add(place);
                else havePlaces = false;
            }
        }
        enrichPhotos(contents);
        save();
        destination.save(owner, cityId, contents, havePlaces, this);
    }

    private void enrichPhotos(List<JSONObject> records) {
        List<JSONObject> unchecked = new ArrayList<>();
        Map<String, List<JSONObject>> names = new HashMap<>();
        for (JSONObject record : records) {
            if (record.optBoolean("photosResolved")) continue;
            // Thumbnails from earlier catalog versions were not screened for symbols.
            for (String key : Arrays.asList("photo", "photoPage", "artist", "license", "licenseUrl")) record.remove(key);
            unchecked.add(record);
            String name = fileTitle(record.optString("imageName"));
            if (isTouristPhotoName(name)) names.computeIfAbsent(name, key -> new ArrayList<>()).add(record);
        }
        if (unchecked.isEmpty()) return;
        try {
            applyPhotos(names);
        } catch (IOException | JSONException error) {
            Log.d(TAG, "Commons attribution unavailable", error);
            return;
        }
        for (JSONObject record : unchecked) {
            if (!record.optString("id").startsWith("wiki_c_") || record.has("photo")) {
                markPhotosResolved(record);
            }
        }

        // If a city's lead image is a flag or coat of arms, inspect a bounded sample of its article.
        // Never fan out a Commons request for every search result.
        List<String> cityPages = new ArrayList<>();
        Map<Integer, JSONObject> cityRecords = new HashMap<>();
        for (JSONObject record : unchecked) {
            if (!record.optString("id").startsWith("wiki_c_") || record.has("photo") || cityPages.size() == 3) continue;
            cityPages.add(record.optString("page"));
            cityRecords.put(record.optInt("page"), record);
        }
        if (cityPages.isEmpty()) return;
        try {
            Map<String, List<JSONObject>> alternatives = new LinkedHashMap<>();
            for (JSONObject article : pages(api(request(WIKIPEDIA, "query").appendQueryParameter("prop", "images")
                    .appendQueryParameter("pageids", TextUtils.join("|", cityPages))
                    .appendQueryParameter("imlimit", "45")))) {
                JSONObject record = cityRecords.get(article.optInt("pageid"));
                JSONArray images = article.optJSONArray("images");
                if (record == null || images == null) continue;
                List<String> candidates = new ArrayList<>();
                String primary = fileTitle(record.optString("imageName"));
                for (int i = 0; i < images.length(); i++) {
                    JSONObject image = images.optJSONObject(i);
                    if (image == null) continue;
                    String name = fileTitle(image.optString("title"));
                    if (!name.equals(primary) && isTouristPhotoName(name)) candidates.add(name);
                }
                candidates.sort(Comparator.comparingInt(WikiCatalog::photoPriority));
                for (String name : candidates.subList(0, Math.min(7, candidates.size()))) {
                    alternatives.computeIfAbsent(name, key -> new ArrayList<>()).add(record);
                }
            }
            applyPhotos(alternatives);
            for (JSONObject record : cityRecords.values()) markPhotosResolved(record);
        } catch (IOException | JSONException error) {
            Log.d(TAG, "No alternative city photos could be checked", error);
        }
    }

    private void applyPhotos(Map<String, List<JSONObject>> names) throws IOException, JSONException {
        if (names.isEmpty()) return;
        Map<String, JSONObject> files = new HashMap<>();
        for (JSONObject page : pages(api(request(COMMONS, "query")
                .appendQueryParameter("titles", TextUtils.join("|", names.keySet()))
                .appendQueryParameter("prop", "imageinfo").appendQueryParameter("iiurlwidth", "500")
                .appendQueryParameter("iiprop", "url|mime|extmetadata")
                .appendQueryParameter("iiextmetadatafilter", "Artist|Attribution|LicenseShortName|LicenseUrl|ObjectName")))) {
            JSONObject image = first(page.optJSONArray("imageinfo"));
            if (image != null) files.put(page.optString("title"), image);
        }
        for (Map.Entry<String, List<JSONObject>> entry : names.entrySet()) {
            JSONObject image = files.get(entry.getKey());
            if (image == null || !image.optString("mime").matches("image/(jpeg|webp)")) continue;
            JSONObject meta = image.optJSONObject("extmetadata");
            if (meta == null || !isTouristPhotoName(entry.getKey() + " " + metadata(meta, "ObjectName")
                    + ".jpg")) continue;
            String license = metadata(meta, "LicenseShortName");
            String photoPage = image.optString("descriptionurl");
            String thumbnail = Uri.parse(image.optString("thumburl")).buildUpon().clearQuery().build().toString();
            String attribution = metadata(meta, "Attribution");
            if (attribution.isEmpty()) attribution = metadata(meta, "Artist");
            String author = Html.fromHtml(attribution, Html.FROM_HTML_MODE_LEGACY).toString().trim();
            String licenseUrl = metadata(meta, "LicenseUrl");
            if (!allowedImage(license, author, licenseUrl, photoPage, thumbnail)) continue;
            for (JSONObject record : entry.getValue()) {
                if (record.has("photo")) continue;
                record.put("photo", thumbnail).put("photoPage", photoPage).put("artist", author)
                        .put("license", license).put("licenseUrl", licenseUrl);
                markPhotosResolved(record);
            }
        }
    }

    private static void markPhotosResolved(JSONObject record) {
        try {
            record.put("photosResolved", true);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String fileTitle(String title) {
        String name = title.replace('_', ' ').trim();
        if (name.isEmpty() || name.contains("|")) return "";
        int colon = name.indexOf(':');
        if (colon >= 0) name = name.substring(colon + 1);
        return "File:" + name;
    }

    static boolean isTouristPhotoName(String title) {
        String name = title.toLowerCase(Locale.ROOT);
        return name.matches(".*\\.(jpe?g|webp)$")
                && !name.matches(".*(флаг|герб|эмблем|логотип|flag|coat.of.arms|wappen|herald|emblem|symbol|"
                        + "locator|\\bmap\\b|карта|схема|blank|stamp|postcard|марка|portrait|портрет|icon|logo|painting|гравюр|рисунок).*");
    }

    private static int photoPriority(String title) {
        String name = title.toLowerCase(Locale.ROOT);
        if (name.matches(".*(панорам|panoram|skyline|cityscape|вид на|view of|набережная|улица|street|square).*")) return 0;
        if (name.matches(".*(храм|площадь|музей|museum|church|cathedral|park|парк|вокзал|станция).*")) return 1;
        return 2;
    }

    private static boolean allowedImage(String license, String artist, String licenseUrl, String page, String url) {
        if (!trusted(page, "commons.wikimedia.org") || !trustedThumbnail(url)) return false;
        if (license.equals("Public domain") || license.startsWith("CC0")) return true;
        if (!license.matches("CC BY(?:-SA)? [1-4]\\.\\d(?: [A-Z]{2})?") || artist.isEmpty()) return false;
        Uri terms = Uri.parse(licenseUrl);
        return ("https".equals(terms.getScheme()) || "http".equals(terms.getScheme()))
                && "creativecommons.org".equals(terms.getHost());
    }

    private static boolean trusted(String url, String host) {
        Uri parsed = Uri.parse(url);
        return "https".equals(parsed.getScheme()) && host.equals(parsed.getHost());
    }

    private static boolean trustedThumbnail(String url) {
        return trusted(url, "upload.wikimedia.org") || trusted(url, "thumb.wikimedia.org");
    }

    private static String metadata(JSONObject meta, String key) {
        JSONObject item = meta.optJSONObject(key);
        return item == null ? "" : item.optString("value");
    }

    private JSONObject api(Uri.Builder builder) throws IOException, JSONException {
        long delay = nextRequestAt - SystemClock.elapsedRealtime();
        if (delay > 0) SystemClock.sleep(delay);
        nextRequestAt = SystemClock.elapsedRealtime() + 300;
        JSONObject body = new JSONObject(new String(download(builder.build().toString(), 2_500_000),
                StandardCharsets.UTF_8));
        JSONObject apiError = body.optJSONObject("error");
        if (apiError != null) {
            String code = apiError.optString("code", "unknown");
            if ("ratelimited".equals(code) || "maxlag".equals(code)) {
                nextRequestAt = SystemClock.elapsedRealtime() + 5000;
            }
            throw new IOException("MediaWiki API " + code);
        }
        return body;
    }

    private static Uri.Builder request(String endpoint, String action) {
        return Uri.parse(endpoint).buildUpon().appendQueryParameter("action", action)
                .appendQueryParameter("format", "json").appendQueryParameter("formatversion", "2");
    }

    private static List<JSONObject> pages(JSONObject root) {
        JSONObject query = root.optJSONObject("query");
        JSONArray pages = query == null ? null : query.optJSONArray("pages");
        List<JSONObject> result = new ArrayList<>();
        if (pages != null) {
            for (int i = 0; i < pages.length(); i++) {
                JSONObject item = pages.optJSONObject(i);
                if (item != null) result.add(item);
            }
        }
        return result;
    }

    private static JSONObject first(JSONArray array) { return array == null ? null : array.optJSONObject(0); }

    private static byte[] download(String url, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(7000);
        connection.setRequestProperty("User-Agent", AGENT);
        try {
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("Wikimedia HTTP " + code);
            try (InputStream input = connection.getInputStream()) {
                return read(input, limit);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] read(InputStream input, int limit) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > limit) throw new IOException("Cache or response too large");
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        }
    }

    private void open() {
        if (opened) return;
        opened = true;
        if (!file.getBaseFile().exists()) return;
        try (InputStream cached = file.openRead()) {
            JSONArray list = new JSONArray(new String(read(cached, 600_000), StandardCharsets.UTF_8));
            for (int i = 0; i < list.length(); i++) {
                JSONObject value = list.getJSONObject(i);
                String id = value.optString("id");
                if (isWikiId(id)) items.put(id, value);
            }
        } catch (IOException | JSONException error) {
            Log.w(TAG, "Could not read the public catalog cache", error);
        }
    }

    private void putAll(List<JSONObject> records) {
        for (JSONObject record : records) {
            String id = record.optString("id");
            items.remove(id);
            items.put(id, record);
        }
        while (items.size() > MAX_ITEMS) items.remove(items.keySet().iterator().next());
    }

    private void save() {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) return;
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(new JSONArray(items.values()).toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException error) {
            if (output != null) file.failWrite(output);
            Log.w(TAG, "Could not store the public catalog cache", error);
        }
    }

    File cachedPhoto(Item item) {
        File image = photoPath(item);
        return image.isFile() ? image : null;
    }

    private File photoPath(Item item) {
        return new File(directory, item.id + "_" + Integer.toHexString(item.photoUrl.hashCode()) + ".img");
    }

    synchronized File photoFile(Item item) throws IOException {
        if (item.savedPhoto != null && item.savedPhoto.isFile()) return item.savedPhoto;
        if (!isWikiId(item.id) || !trustedThumbnail(item.photoUrl)) return null;
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) return null;
        File cached = cachedPhoto(item);
        if (cached != null) {
            cached.setLastModified(System.currentTimeMillis());
            return cached;
        }
        File image = photoPath(item);
        byte[] bytes = download(item.photoUrl, 1_000_000);
        AtomicFile atomic = new AtomicFile(image);
        FileOutputStream output = atomic.startWrite();
        try {
            output.write(bytes);
            atomic.finishWrite(output);
        } catch (IOException error) {
            atomic.failWrite(output);
            throw error;
        }
        File[] images = directory.listFiles((dir, name) -> name.endsWith(".img"));
        if (images != null) {
            Arrays.sort(images, Comparator.comparingLong(File::lastModified));
            long total = 0;
            for (File entry : images) total += entry.length();
            for (File entry : images) {
                if (total <= IMAGE_BUDGET) break;
                long length = entry.length();
                if (!entry.equals(image) && entry.delete()) total -= length;
            }
        }
        return image;
    }
}
