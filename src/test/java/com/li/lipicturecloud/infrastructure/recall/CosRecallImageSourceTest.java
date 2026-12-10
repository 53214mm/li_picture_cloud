package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.RecallImageSource;
import com.li.lipicturecloud.application.recall.UnderstandingModel;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;
import org.apache.http.client.methods.HttpRequestBase;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Instant;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CosRecallImageSourceTest {
    private final PictureMapper pictures = mock(PictureMapper.class);
    private final CosManager cos = mock(CosManager.class);
    private final CosRecallImageSource source = new CosRecallImageSource(pictures,cos,URI.create("https://cos.test"));
    private final Asset asset = new Asset(1,AssetKind.IMAGE,AssetOrigin.CLOUD,3,5L,2L,null,null,null,
            Instant.EPOCH,16,9,AssetStatus.PROCESSING,null,1,Instant.EPOCH,null,"t1",null);
    private final String rule = "imageMogr2/auto-orient/thumbnail/1600x1600>/format/jpg/quality/88";

    private Picture picture() {
        Picture p = new Picture();
        p.setSpaceId(5L);
        p.setUrl("https://cos.test/space/preview.webp");
        p.setOriginalUrl("https://cos.test/space/image.png");
        when(pictures.selectById(2L)).thenReturn(p);
        return p;
    }

    private ByteArrayInputStream image(String key,byte[] bytes) {
        var input = new ByteArrayInputStream(bytes);
        var object = new COSObject();
        object.setObjectContent(new COSObjectInputStream(input,mock(HttpRequestBase.class)));
        when(cos.getObjectWithImageProcess(key,rule)).thenReturn(object);
        return input;
    }

    @Test void downloadsOriginalUsingExactExperimentRule() {
        picture();
        byte[] jpeg = {(byte) 255,(byte) 216,(byte) 255,0};
        image("space/image.png", jpeg);
        assertThat(source.load(asset)).containsExactly(jpeg);
    }

    @Test void missingOriginalUsesDerivedObjectInSameBucket() {
        picture().setOriginalUrl(null);
        image("space/preview.webp",new byte[]{-1,-40,-1});
        assertThat(source.load(asset)).hasSize(3);
    }

    @Test void rejectsNonJpeg() {
        picture();
        image("space/image.png", new byte[]{0,0});
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(UnderstandingModel.RetryableException.class)
                .hasMessage("IMAGE_NOT_JPEG");
    }

    @Test void readsOnlyLimitPlusOneByte() {
        picture();
        var input = image("space/image.png", new byte[4*1024*1024+100]);
        assertThatThrownBy(() -> source.load(asset)).hasMessage("IMAGE_TOO_LARGE");
        assertThat(input.available()).isEqualTo(99);
    }

    @Test void missingDeletedAndMovedPicturesAreGone() {
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(RecallImageSource.GoneException.class);
        var p = picture();
        p.setIsDelete(1);
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(RecallImageSource.GoneException.class);
        p.setIsDelete(0);
        p.setSpaceId(6L);
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(RecallImageSource.GoneException.class);
        verifyNoInteractions(cos);
    }
}
