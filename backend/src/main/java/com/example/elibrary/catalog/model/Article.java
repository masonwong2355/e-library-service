package com.example.elibrary.catalog.model;

import java.util.UUID;


import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "article")
public class Article {

    @Id
    private UUID id;

    private UUID journalId;
    private String title;
    private String authors;

    @Column(name = "abstract")
    private String summary;

    @Column(name = "object_key")
    private String objectKey;

    @Column(name = "content_type")
    private String contentType;

    private int startPage;

    protected Article() {
    }
}
