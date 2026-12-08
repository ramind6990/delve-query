package com.rmrx.delvequery.api;

import java.util.NoSuchElementException;

import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import com.rmrx.delvequery.persistence.Databases;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shows the table agent's input packet of a table of the active datasource (for inspection).
 * {@code ?format=text} gives the line text the agent reads; the default is the JSON source.
 */
@RestController
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/packets")
public class PacketController {

    private static final MediaType TEXT = new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8);

    private final PacketBuilder builder;
    private final Databases databases;

    public PacketController(PacketBuilder builder, Databases databases) {
        this.builder = builder;
        this.databases = databases;
    }

    @GetMapping("/{schema}/{relation}")
    public ResponseEntity<?> packet(@PathVariable String schema, @PathVariable String relation,
                                    @RequestParam(defaultValue = "json") String format) {
        String ds = databases.activeName();
        return "text".equals(format)
                ? ResponseEntity.ok().contentType(TEXT).body(builder.text(ds, schema, relation))
                : ResponseEntity.ok(builder.build(ds, schema, relation));
    }

    /** One column's full block: what the agent reads for a column of a wide table. */
    @GetMapping("/{schema}/{relation}/columns/{column}")
    public ResponseEntity<?> column(@PathVariable String schema, @PathVariable String relation,
                                    @PathVariable String column, @RequestParam(defaultValue = "json") String format) {
        String ds = databases.activeName();
        return "text".equals(format)
                ? ResponseEntity.ok().contentType(TEXT).body(builder.columnText(ds, schema, relation, column))
                : ResponseEntity.ok(builder.column(ds, schema, relation, column));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e) {
        return e.getMessage();
    }
}
