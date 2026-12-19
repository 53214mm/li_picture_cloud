package com.li.lipicturecloud.controller;

import com.fasterxml.jackson.databind.*;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.common.*;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.OptionalLong;
import static com.li.lipicturecloud.application.keep.KeepApiException.*;

@RestController
@ConditionalOnProperty(name={"app.device.enabled","app.recall.enabled"},havingValue="true")
@RequestMapping(value="/recall/keeps/{assetId}",produces="application/json")
@RequiredArgsConstructor
public class KeepController {
    private final UserService users;
    private final DesktopCaller caller;
    private final KeepService service;
    private final ObjectMapper json;

    // Do not let argument converters parse a body or number before identity checks.
    private DesktopContext identity(HttpServletRequest request,HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        long user=users.getLoginUser(request).getId();
        return caller.resolve(request.getHeader("X-LPC-Device"),user).orElseThrow(KeepApiException::missing);
    }

    @PutMapping
    public BaseResponse<KeepView> keep(@PathVariable String assetId,HttpServletRequest request,HttpServletResponse response) {
        var who=identity(request,response);
        long asset=id(assetId);
        var body=body(request);
        String search=body.path("searchId").textValue();
        if (search==null || !search.matches("[A-Za-z0-9_-]{1,128}")) throw bad();
        var rev=body.has("rev")?OptionalLong.of(id(body.get("rev").textValue())):OptionalLong.empty();
        return ResultUtils.success(service.keep(who,asset,search,note(body),rev));
    }

    @PatchMapping
    public BaseResponse<KeepView> patch(@PathVariable String assetId,HttpServletRequest request,HttpServletResponse response) {
        var who=identity(request,response);
        long asset=id(assetId);
        var body=body(request);
        if (!body.has("note")) throw bad();
        return ResultUtils.success(service.editNote(who,asset,note(body).value(),id(body.path("rev").textValue())));
    }

    @DeleteMapping
    public BaseResponse<Boolean> delete(@PathVariable String assetId,HttpServletRequest request,HttpServletResponse response) {
        var who=identity(request,response);
        String[] values=request.getParameterValues("rev");
        if (values==null || values.length!=1) throw bad();
        service.unkeep(who,id(assetId),id(values[0]));
        return ResultUtils.success(true);
    }

    private long id(String value) {
        if (value==null || !value.matches("[1-9][0-9]{0,18}")) throw bad();
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { throw bad(); }
    }

    private JsonNode body(HttpServletRequest request) {
        try {
            JsonNode node=json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readValue(request.getInputStream());
            if (!node.isObject()) throw bad();
            return node;
        } catch (IOException invalid) { throw bad(); }
    }

    private NoteChange note(JsonNode body) {
        if (!body.has("note")) return NoteChange.absent();
        var value=body.get("note");
        if (!value.isNull() && !value.isTextual()) throw bad();
        return NoteChange.of(value.textValue());
    }
}
