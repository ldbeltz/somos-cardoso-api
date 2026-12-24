package com.api.somoscardoso.gallery

import org.springframework.core.io.FileSystemResource
import org.springframework.http.*
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile

@RestController
@RequestMapping("/api/v1/photos")
class PhotoController(private val service: PhotoService) {
  @GetMapping fun list() = service.list()

  @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
  @ResponseStatus(HttpStatus.CREATED)
  fun upload(authentication: Authentication, @RequestParam("file") file: MultipartFile) =
      service.upload(authentication.name, file)

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  fun delete(authentication: Authentication, @PathVariable id: Long) =
      service.delete(authentication.name, id)

  @GetMapping("/{id}")
  fun image(@PathVariable id: Long): ResponseEntity<FileSystemResource> {
    val (file, type) = service.image(id)
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noCache().cachePrivate())
        .contentType(MediaType.parseMediaType(type))
        .body(file)
  }
}
